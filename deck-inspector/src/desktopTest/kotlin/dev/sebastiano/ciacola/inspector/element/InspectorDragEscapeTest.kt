package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.HsvColor
import dev.sebastiano.ciacola.inspector.design.SaturationValueCanvas
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Esc while an inspector slider or colour picker drag is still held down. The Studio's Esc rolls the
 * element gesture back ([DocumentElementInspectorController.cancelGesture]); the document goes back
 * to how it was at the press, and the rest of the drag, up to the release, changes nothing and adds
 * no undo step. Before the fix each later move was saved as an undo step of its own.
 */
@OptIn(ExperimentalTestApi::class)
class InspectorDragEscapeTest {

    private fun doc() = DeckDocument(
        id = "inspector-drag-escape",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                    ),
                ),
            ),
        ),
    )

    private class Fixture(val store: DeckDocumentStore, val controller: DocumentElementInspectorController, val initial: DeckDocument)

    private fun ComposeUiTest.mountInspector(): Fixture {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(388.dp, 4000.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return Fixture(store, c, store.document)
    }

    /** A saturation and brightness canvas that writes the picked saturation as the box opacity. */
    private fun ComposeUiTest.mountColorCanvas(): Fixture {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("box")
        }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(300.dp, 200.dp)) {
                    SaturationValueCanvas(
                        tokenId = "fill",
                        label = "Fill",
                        hsv = HsvColor(hue = 0.5f, saturation = 1f, value = 1f, alpha = 1f),
                        onGestureStart = { c.beginGesture("Adjust fill") },
                        onGestureEnd = { c.commitGesture() },
                        onSatValChanged = { saturation, _, inGesture ->
                            val patch = buildJsonObject { put("opacity", (saturation * 100f).toInt() / 100.0) }
                            c.applyPatchAtCurrentBeat("Edit fill", patch, useActiveGesture = inGesture)
                        },
                        testTag = "sv",
                    )
                }
            }
        }
        waitForIdle()
        return Fixture(store, c, store.document)
    }

    /** Drags [tag] along +x, cancels the gesture as Esc does, drags on and releases. */
    private fun ComposeUiTest.dragWithEscape(f: Fixture, tag: String, start: Float) {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        node.performTouchInput {
            down(Offset(width * start, height / 2f))
            repeat(4) { moveBy(Offset(width * 0.05f, 0f), delayMillis = 16L) }
        }
        waitForIdle()
        assertTrue(f.controller.hasActiveTransaction, "the drag is open before Esc")
        assertNotEquals(f.initial, f.store.document, "the drag edits before Esc")

        runOnIdle { assertTrue(f.controller.cancelGesture(), "Esc cancels the open gesture") }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "Esc puts the document back as it was at the press")

        node.performTouchInput { repeat(5) { moveBy(Offset(width * 0.05f, 0f), delayMillis = 16L) } }
        waitForIdle()
        assertEquals(f.initial, f.store.document, "the drag after Esc edits nothing while the pointer is still down")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the drag after Esc saves no edits")
        node.performTouchInput { up() }
        waitForIdle()

        assertFalse(f.store.hasOpenTransaction, "no transaction stays open")
        assertEquals(f.initial, f.store.document, "the release changes nothing")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the cancelled drag adds no undo step")
    }

    private fun ComposeUiTest.dragToTheEnd(f: Fixture, tag: String, start: Float) {
        onNodeWithTag(tag, useUnmergedTree = true).performTouchInput {
            down(Offset(width * start, height / 2f))
            repeat(6) { moveBy(Offset(width * 0.05f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertFalse(f.store.hasOpenTransaction)
        assertNotEquals(f.initial, f.store.document, "the drag edits")
        assertEquals(1, f.store.undoHistoryLabels().size, "one drag is one undo step: ${f.store.undoHistoryLabels()}")
    }

    @Test
    fun escCancelsAnOpacitySliderDrag() = runComposeUiTest {
        val f = mountInspector()
        dragWithEscape(f, "ciacola-doc-opacity-slider", start = 0.3f)
    }

    @Test
    fun anOpacitySliderDragWithoutEscIsOneUndoStep() = runComposeUiTest {
        val f = mountInspector()
        dragToTheEnd(f, "ciacola-doc-opacity-slider", start = 0.3f)
    }

    @Test
    fun escCancelsAColorCanvasDrag() = runComposeUiTest {
        val f = mountColorCanvas()
        dragWithEscape(f, "sv", start = 0.2f)
    }

    @Test
    fun aColorCanvasDragWithoutEscIsOneUndoStep() = runComposeUiTest {
        val f = mountColorCanvas()
        dragToTheEnd(f, "sv", start = 0.2f)
    }
}
