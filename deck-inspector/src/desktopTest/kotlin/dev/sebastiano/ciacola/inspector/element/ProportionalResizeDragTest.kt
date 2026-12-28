package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Shift held while a corner handle is dragged on the stage keeps the proportions of what is selected. */
@OptIn(ExperimentalTestApi::class)
class ProportionalResizeDragTest {

    private val start = FrameSpec(x = 400.0, y = 200.0, w = 400.0, h = 200.0)

    /** What the window says about the modifier keys. A key press changes it without a pointer event. */
    private class TestWindow : WindowInfo {
        override val isWindowFocused: Boolean = true
        override var keyboardModifiers: PointerKeyboardModifiers by mutableStateOf(PointerKeyboardModifiers())
    }

    private fun shape(id: String, frame: FrameSpec) = NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun controller(vararg nodes: NodeSpec, beat: Int = 0): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "proportional-drag",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", beat)
            selectNodes(nodes.mapTo(LinkedHashSet()) { it.id }, primaryId = nodes.first().id)
        }
    }

    private fun DocumentElementInspectorController.node(id: String): NodeSpec = store.document.slides.single().nodes.single { it.id == id }

    /** Mounts the stage at half a dp per stage unit. */
    private fun ComposeUiTest.mount(c: DocumentElementInspectorController, window: WindowInfo = TestWindow()) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = c, stageScale = density.density * 0.5f)
                    }
                }
            }
        }
        waitForIdle()
    }

    /** Presses [handle] of [id] and drags it by ([dx], [dy]) stage units. The button stays down. */
    private fun ComposeUiTest.pull(id: String, handle: String, dx: Float, dy: Float) {
        val step = Offset(dx, dy) * (density.density * 0.5f / 10f)
        onNodeWithTag("ciacola-stage-resize-handle-$id-$handle", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(step) }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.letGo() {
        onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput { release() }
        waitForIdle()
    }

    private fun ComposeUiTest.withShift(block: () -> Unit) {
        val overlay = onNodeWithTag("ciacola-doc-stage-direct-edit")
        overlay.performKeyInput { keyDown(Key.ShiftLeft) }
        block()
        overlay.performKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
    }

    @Test
    fun `a corner drag with shift keeps the proportions as one undo step`() = runComposeUiTest {
        val c = controller(shape("box", start))
        mount(c)
        withShift {
            pull("box", "SE", 100f, 10f)
            onNodeWithText("500 × 250", useUnmergedTree = true).assertExists() // The size while the button is down.
            letGo()
        }
        assertEquals(start.copy(w = 500.0, h = 250.0), c.node("box").frame)
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step")
        runOnIdle { c.store.undo() }
        assertEquals(start, c.node("box").frame)
    }

    @Test
    fun `a corner drag without shift still changes both sides on their own`() = runComposeUiTest {
        val c = controller(shape("box", start))
        mount(c)
        pull("box", "SE", 100f, 10f)
        letGo()
        assertEquals(start.copy(w = 500.0, h = 210.0), c.node("box").frame)
    }

    @Test
    fun `an edge drag with shift changes one side`() = runComposeUiTest {
        val c = controller(shape("box", start))
        mount(c)
        withShift {
            pull("box", "E", 100f, 10f)
            letGo()
        }
        assertEquals(start.copy(w = 500.0), c.node("box").frame)
    }

    @Test
    fun `shift pressed or released while the pointer rests works at once`() = runComposeUiTest {
        val window = TestWindow()
        val c = controller(shape("box", start))
        mount(c, window)
        pull("box", "SE", 100f, 10f)
        assertEquals(start.copy(w = 500.0, h = 210.0), c.node("box").frame, "before the key")

        runOnIdle { window.keyboardModifiers = PointerKeyboardModifiers(isShiftPressed = true) }
        waitForIdle()
        assertEquals(start.copy(w = 500.0, h = 250.0), c.node("box").frame, "the key is down")

        runOnIdle { window.keyboardModifiers = PointerKeyboardModifiers() }
        waitForIdle()
        assertEquals(start.copy(w = 500.0, h = 210.0), c.node("box").frame, "the key is up again")

        runOnIdle { window.keyboardModifiers = PointerKeyboardModifiers(isShiftPressed = true) }
        waitForIdle()
        letGo()
        assertEquals(start.copy(w = 500.0, h = 250.0), c.node("box").frame, "the release keeps what the stage showed")
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step")

        runOnIdle { window.keyboardModifiers = PointerKeyboardModifiers() }
        waitForIdle()
        assertEquals(start.copy(w = 500.0, h = 250.0), c.node("box").frame, "a key after the drag changes nothing")
    }

    @Test
    fun `shift after a cancelled drag changes nothing`() = runComposeUiTest {
        val window = TestWindow()
        val c = controller(shape("box", start))
        mount(c, window)
        pull("box", "SE", 100f, 10f)
        runOnIdle { c.cancelGesture() }
        runOnIdle { window.keyboardModifiers = PointerKeyboardModifiers(isShiftPressed = true) }
        waitForIdle()
        assertEquals(start, c.node("box").frame)
        letGo()
        assertEquals(emptyList(), c.store.undoHistoryLabels())
    }

    @Test
    fun `a guide sets the width and the height follows`() = runComposeUiTest {
        val c = controller(shape("box", start))
        mount(c)
        withShift {
            // The right edge comes to 955, 5 units from the middle of the slide.
            pull("box", "SE", 155f, 20f)
            letGo()
        }
        assertEquals(start.copy(w = 560.0, h = 280.0), c.node("box").frame)
    }

    @Test
    fun `several elements keep the proportions of their common frame`() = runComposeUiTest {
        val c = controller(
            shape("a", FrameSpec(x = 200.0, y = 200.0, w = 200.0, h = 100.0)),
            shape("b", FrameSpec(x = 600.0, y = 400.0, w = 200.0, h = 100.0)),
        )
        mount(c)
        withShift {
            pull(MULTI_SELECTION_HANDLE_KEY, "SE", 120f, 0f)
            letGo()
        }
        assertEquals(FrameSpec(x = 200.0, y = 200.0, w = 240.0, h = 120.0), c.node("a").frame)
        assertEquals(FrameSpec(x = 680.0, y = 440.0, w = 240.0, h = 120.0), c.node("b").frame)
        assertEquals(1, c.store.undoHistoryLabels().size, "one undo step")
    }

    @Test
    fun `on a later build step only that step gets the new size`() = runComposeUiTest {
        val c = controller(shape("box", start), beat = 1)
        c.editAllBuilds = false
        mount(c)
        withShift {
            pull("box", "SE", 100f, 10f)
            letGo()
        }
        assertEquals(start, c.node("box").frame, "the first build")
        assertEquals(start.copy(w = 500.0, h = 250.0), JsonMergePatch.resolveNodeAtBeat(c.node("box"), 1).frame)
    }

    @Test
    fun `a thin bar keeps its proportions below the least size`() = runComposeUiTest {
        val bar = start.copy(w = 300.0, h = 10.0)
        val c = controller(shape("bar", bar))
        mount(c)
        withShift {
            pull("bar", "SE", 60f, 0f)
            letGo()
        }
        assertEquals(bar.copy(w = 360.0, h = 12.0), c.node("bar").frame)
    }
}
