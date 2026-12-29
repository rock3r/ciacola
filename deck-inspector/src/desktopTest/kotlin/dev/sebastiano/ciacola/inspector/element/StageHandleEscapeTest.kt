package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Vec2
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Esc while a stage handle drag is still held down (the Studio's Esc cancels the element gesture).
 * The document goes back to how it was at the press, and the rest of the drag changes nothing and
 * adds no undo step. Before the fix, the next move opened a new gesture and the release committed it.
 */
@OptIn(ExperimentalTestApi::class)
class StageHandleEscapeTest {

    private val box = NodeSpec(
        id = "box",
        frame = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
    )

    private val lens = NodeSpec(
        id = "lens",
        frame = FrameSpec(x = 1000.0, y = 600.0, w = 300.0, h = 300.0),
        loupe = LoupePayload(target = "box", mode = LoupeModes.GLASS, anchor = Vec2(600.0, 300.0)),
    )

    private fun doc() = DeckDocument(
        id = "stage-handle-escape",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(SlideSpec(id = "s1", nodes = listOf(box, lens))),
    )

    private fun ComposeUiTest.mount(select: String): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode(select)
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                }
            }
        }
        waitForIdle()
        return store to c
    }

    private fun ComposeUiTest.centerOf(tag: String): Offset {
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit").fetchSemanticsNode().boundsInRoot
        return onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center - overlay.topLeft
    }

    /** Drags from [tag] along +x, cancels the element gesture as Esc does, drags on and releases. */
    private fun ComposeUiTest.dragWithEscape(store: DeckDocumentStore, c: DocumentElementInspectorController, tag: String) {
        val start = centerOf(tag)
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        val initial = store.document
        overlay.performMouseInput {
            moveTo(start)
            press()
            for (i in 1..6) moveTo(start + Offset(i * 12f, i * 6f))
        }
        waitForIdle()
        assertTrue(c.hasActiveTransaction, "the drag is open before Esc")
        assertNotEquals(initial, store.document, "the drag edits before Esc")

        runOnIdle { assertTrue(c.cancelGesture()) }
        waitForIdle()
        assertEquals(initial, store.document, "Esc puts the document back as it was at the press")

        overlay.performMouseInput { for (i in 7..14) moveTo(start + Offset(i * 12f, i * 6f)) }
        waitForIdle()
        assertEquals(initial, store.document, "the drag after Esc edits nothing while the button is still down")
        assertFalse(c.hasActiveTransaction, "the drag after Esc opens no new gesture")
        overlay.performMouseInput { release() }
        waitForIdle()
        assertFalse(store.hasOpenTransaction, "no transaction stays open")
        assertEquals(initial, store.document, "the rest of the drag changes nothing")
        assertEquals(emptyList(), store.undoHistoryLabels(), "the cancelled drag adds no undo step")
    }

    @Test
    fun `Esc cancels a resize handle drag`() = runComposeUiTest {
        val (store, c) = mount("box")
        dragWithEscape(store, c, "ciacola-stage-resize-handle-box-SE")
    }

    /** `Take theirs`, or a recovery copy, replaces the deck while a slow drag goes on. */
    @Test
    fun `a deck that is replaced during a resize ends the resize`() = runComposeUiTest {
        val (store, c) = mount("box")
        val start = centerOf("ciacola-stage-resize-handle-box-SE")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performMouseInput {
            moveTo(start)
            press()
            for (i in 1..6) moveTo(start + Offset(i * 12f, i * 6f))
        }
        waitForIdle()
        assertEquals("box", c.resizePreviewNodeId, "the resize is open")

        val theirs = doc().copy(title = "Theirs")
        runOnIdle { store.applyExternalChange(theirs, label = "Take theirs") }
        waitForIdle()
        overlay.performMouseInput {
            for (i in 7..14) moveTo(start + Offset(i * 12f, i * 6f))
            release()
        }
        waitForIdle()
        assertEquals(theirs, store.document, "the rest of the drag changes nothing")
        assertNull(c.resizePreviewNodeId, "no resize is left open, which would keep the stage from moving elements")
        assertNull(c.resizePreviewFrame)
    }

    @Test
    fun `Esc cancels a rotate drag`() = runComposeUiTest {
        val (store, c) = mount("box")
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performKeyInput { keyDown(PrimaryModifierKey) }
        dragWithEscape(store, c, "ciacola-stage-resize-handle-box-SE")
        overlay.performKeyInput { keyUp(PrimaryModifierKey) }
    }

    @Test
    fun `Esc cancels a loupe anchor drag`() = runComposeUiTest {
        val (store, c) = mount("lens")
        dragWithEscape(store, c, "ciacola-loupe-anchor-handle")
    }
}
