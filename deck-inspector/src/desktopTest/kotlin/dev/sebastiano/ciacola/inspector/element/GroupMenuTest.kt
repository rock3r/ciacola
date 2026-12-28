package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** Group and Ungroup in the right-click menu of an element. */
class GroupMenuTest {

    private fun box(id: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x, 10.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private fun controller(vararg nodes: NodeSpec): DocumentElementInspectorController {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "group-menu", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    }

    private fun DocumentElementInspectorController.command(label: String): CiacolaContextMenuEntry.Action? =
        DocumentElementArrangeOps.buildNodeContextMenuEntries(this, selectedNodeIds, null)
            .filterIsInstance<CiacolaContextMenuEntry.Action>()
            .singleOrNull { it.label == label }

    private fun DocumentElementInspectorController.offers(vararg ids: String): List<String> {
        selectNodes(ids.toSet(), primaryId = ids.first())
        return listOf("Group", "Ungroup").filter { command(it) != null }
    }

    @Test
    fun `the menu groups the selection and ungroups it, each in one undo step`() {
        val c = controller(box("a", 10.0), box("b", 100.0), box("c", 200.0))
        val before = c.store.document
        assertEquals(listOf("Group"), c.offers("a", "b"))
        val group = checkNotNull(c.command("Group"))
        assertNull(group.shortcutHint)
        group.onClick()

        val grouped = c.store.document
        assertEquals(listOf("group-1", "c"), grouped.slides.single().nodes.map { it.id })
        assertEquals(setOf("group-1"), c.selectedNodeIds)
        assertNull(c.command("Group"))
        checkNotNull(c.command("Ungroup")).onClick()

        assertEquals(before, c.store.document)
        assertEquals(setOf("a", "b"), c.selectedNodeIds)

        c.store.undo()
        assertEquals(grouped, c.store.document)
        c.store.undo()
        assertEquals(before, c.store.document)
        assertFalse(c.store.canUndo)
    }

    @Test
    fun `the menu offers only what it can do`() {
        val children = ContainerPayload(children = listOf(box("x", 0.0), box("y", 60.0)))
        val frame = FrameSpec(0.0, 100.0, 300.0, 100.0)
        val plain = NodeSpec(id = "plain", frame = frame, stack = children)
        val animated = NodeSpec(
            id = "animated",
            frame = frame,
            stack = ContainerPayload(children = listOf(box("z", 0.0))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve")),
        )
        val row = NodeSpec(id = "row", frame = frame, row = ContainerPayload(children = listOf(box("r1", 0.0), box("r2", 0.0))))
        val c = controller(box("a", 10.0), plain, animated, row)
        assertEquals(emptyList(), c.offers("a"))
        assertEquals(listOf("Ungroup"), c.offers("plain"))
        assertEquals(listOf("Group"), c.offers("a", "plain"))
        assertEquals(listOf("Group"), c.offers("x", "y"))
        assertEquals(emptyList(), c.offers("a", "x"))
        assertEquals(emptyList(), c.offers("animated"))
        assertEquals(emptyList(), c.offers("row"))
        assertEquals(emptyList(), c.offers("r1", "r2"))
    }

    @Test
    fun `a typed value is saved before the group is made`() {
        val c = controller(box("a", 10.0), box("b", 100.0))
        var saves = 0
        DocumentElementArrangeOps.registerHostCallbacks(c, StageHostCallbacks(onSaveTypedValues = { saves++ }))
        try {
            c.offers("a", "b")
            assertEquals(0, saves, "the menu itself saves nothing")
            checkNotNull(c.command("Group")).onClick()
            assertEquals(1, saves)
            checkNotNull(c.command("Ungroup")).onClick()
            assertEquals(2, saves)
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(c)
        }
    }
}
