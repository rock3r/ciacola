package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StageDragSnapTest {

    @Test
    fun thirtyFrameDragPreviewCommitsSingleSnappedDocumentStoreEditOnRelease() {
        val initialDoc = DeckDocument(
            id = "drag-test",
            title = "Drag Test",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(
                        NodeSpec(
                            id = "s1:card",
                            frame = FrameSpec(x = 100.0, y = 120.0, w = 300.0, h = 160.0),
                            text = TextPayload(value = RichTextValue.Plain("Card")),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(
            initialDocument = initialDoc,
            initialLoad = dev.sebastiano.ciacola.document.DeckLoadState.Loaded,
        )
        val controller = DocumentElementInspectorController(store)
        controller.selectNode("s1:card")

        // 30 frames of placement-phase drag preview must NOT mutate store.document or push undo steps.
        val initialRev = store.revision
        for (i in 1..30) {
            controller.updateStageDragPreview("s1:card", i * 2.1, i * 1.1)
        }
        assertEquals(initialRev, store.revision, "Placement drag preview must not mutate DeckDocumentStore mid-drag")
        assertFalse(store.canUndo)

        // Release commits ONE edit snapped to 0.5 stage units.
        controller.commitStageDrag("s1:card", 63.24, 33.24)
        assertTrue(store.canUndo)
        val moved = store.document.slides[0].nodes[0].frame!!
        assertEquals(163.0, moved.x)
        assertEquals(153.0, moved.y)

        store.undo()
        assertFalse(store.canUndo, "30-frame drag must undo in exactly one step")
        assertEquals(100.0, store.document.slides[0].nodes[0].frame?.x)
    }
}
