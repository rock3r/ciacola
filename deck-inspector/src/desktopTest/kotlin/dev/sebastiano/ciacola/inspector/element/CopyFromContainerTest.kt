package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ScaleValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A copy of an element from a container is pasted at the slide's top level, at the place the stage showed it. */
class CopyFromContainerTest {

    private fun shape(id: String, frame: FrameSpec?) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun controller(container: NodeSpec, measured: Map<String, Rect> = emptyMap()): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "container-copies",
            title = "Container copies",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()), nodes = listOf(container))),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 0)
            stageBoundsProvider = { measured[it] }
        }
    }

    /** Copies [ids], pastes them and returns the new nodes. A paste without a point moves them by (24, 24). */
    private fun DocumentElementInspectorController.copyAndPaste(ids: Set<String>, at: Offset? = null): List<NodeSpec> {
        selectNodes(ids, primaryId = ids.first())
        assertTrue(DocumentElementArrangeOps.copySelectedNodes(this))
        assertTrue(DocumentElementArrangeOps.pasteNodes(this, at))
        return store.document.slides.single().nodes.drop(1)
    }

    @Test
    fun aChildOfAScaledStackIsPastedWhereItWasDrawn() {
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 400.0, h = 200.0),
            scale = ScaleValue.Uniform(2.0),
            origin = Vec2(0.0, 0.0),
            stack = ContainerPayload(children = listOf(shape("child", FrameSpec(x = 100.0, y = 50.0, w = 100.0, h = 40.0)))),
        )
        // It draws at (400, 200)-(600, 280), so the copy, at its own size, has its centre at (500, 240).
        val pasted = controller(stack).copyAndPaste(setOf("child")).single()
        assertEquals(FrameSpec(x = 474.0, y = 244.0, w = 100.0, h = 40.0), pasted.frame)
    }

    @Test
    fun aChildOfAScaledRowIsPastedAtItsOwnSize() {
        val row = NodeSpec(
            id = "row",
            frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 200.0),
            scale = ScaleValue.Uniform(0.5),
            origin = Vec2(0.0, 0.0),
            row = ContainerPayload(children = listOf(shape("child", null))),
        )
        // Laid out at 200 x 40; the stage measures it through the row's half scale.
        val pasted = controller(row, mapOf("child" to Rect(200f, 100f, 300f, 120f))).copyAndPaste(setOf("child")).single()
        assertEquals(FrameSpec(x = 174.0, y = 114.0, w = 200.0, h = 40.0), pasted.frame)
    }

    /** The command saves an Id still being typed, and the stage has not drawn the element under it yet. */
    @Test
    fun aChildWhoseIdIsStillTypedIsPastedWhereItWasDrawn() {
        val commands = mapOf<String, (DocumentElementInspectorController) -> Boolean>(
            "Copy" to { DocumentElementArrangeOps.copySelectedNodes(it) },
            "Cut" to { DocumentElementArrangeOps.cutSelectedNodes(it) },
        )
        for ((name, command) in commands) {
            val row = NodeSpec(
                id = "row",
                frame = FrameSpec(x = 200.0, y = 100.0, w = 800.0, h = 200.0),
                row = ContainerPayload(children = listOf(shape("first", null), shape("child", null))),
            )
            val c = controller(row, mapOf("child" to Rect(500f, 100f, 700f, 140f)))
            DocumentElementArrangeOps.registerHostCallbacks(
                c,
                StageHostCallbacks(onSaveTypedValues = { c.renameNodeId("s1", "child", "hero") }),
            )
            c.selectNode("child")

            assertTrue(command(c), name)
            assertTrue(DocumentElementArrangeOps.pasteNodes(c), name)

            val pasted = c.store.document.slides.single().nodes.last()
            // A copy goes next to its original. After a cut the place is free.
            val shift = if (name == "Copy") 24.0 else 0.0
            assertEquals(FrameSpec(x = 500.0 + shift, y = 100.0 + shift, w = 200.0, h = 40.0), pasted.frame, name)
        }
    }

    @Test
    fun aCopiedConnectorDoesNotMoveThePasteAwayFromThePointer() {
        val link = NodeSpec(id = "link", connector = ConnectorPayload(from = "a", to = "b"))
        val stack = NodeSpec(
            id = "stack",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 1600.0, h = 800.0),
            stack = ContainerPayload(
                children = listOf(
                    shape("a", FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0)),
                    shape("b", FrameSpec(x = 200.0, y = 0.0, w = 100.0, h = 100.0)),
                    link,
                ),
            ),
        )
        // The stage measures a connector as its whole container.
        val c = controller(stack, mapOf("link" to Rect(100f, 100f, 1700f, 900f)))
        val pasted = c.copyAndPaste(linkedSetOf("a", "b", "link"), at = Offset(1000f, 500f))
        assertEquals(3, pasted.size)
        val (a, b, copiedLink) = pasted
        assertEquals(FrameSpec(x = 850.0, y = 450.0, w = 100.0, h = 100.0), a.frame, "the two shapes are centred on the pointer")
        assertEquals(FrameSpec(x = 1050.0, y = 450.0, w = 100.0, h = 100.0), b.frame)
        assertNull(copiedLink.frame, "its ends place it")
        val connector = assertNotNull(copiedLink.connector)
        assertEquals(listOf(a.id, b.id), listOf(connector.from, connector.to))
    }
}
