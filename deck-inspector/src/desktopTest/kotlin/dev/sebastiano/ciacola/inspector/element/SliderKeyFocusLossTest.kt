package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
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
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * An inspector slider moved with a key whose release goes somewhere else. Jewel's slider ends the
 * edit only when the key comes up on it. The edit used to stay open when the focus left first, and
 * the store then refused the edits after it.
 */
@OptIn(ExperimentalTestApi::class)
class SliderKeyFocusLossTest {

    private val slider = "ciacola-doc-opacity-slider"
    private val elsewhere = FocusRequester()
    private val window = object : WindowInfo {
        override var isWindowFocused: Boolean by mutableStateOf(true)
    }

    private class Fixture(val store: DeckDocumentStore, val controller: DocumentElementInspectorController) {
        fun opacity(id: String): Double = store.document.slides.single().nodes.single { it.id == id }.opacity
    }

    private fun box(id: String, x: Double, opacity: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 200.0, w = 200.0, h = 200.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
        opacity = opacity,
    )

    private fun ComposeUiTest.mountInspector(): Fixture {
        val doc = DeckDocument(
            id = "slider-key-focus",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(box("a", 100.0, 0.8), box("b", 500.0, 0.3)))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("a")
        }
        setKeymapContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(388.dp, 4000.dp)) {
                        DocumentElementInspectorUi(controller = controller)
                        Box(Modifier.size(1.dp).focusRequester(elsewhere).focusable())
                    }
                }
            }
        }
        waitForIdle()
        return Fixture(store, controller)
    }

    private fun ComposeUiTest.keyDown(key: Key) {
        onRoot().performKeyInput { keyDown(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.keyUp(key: Key) {
        onRoot().performKeyInput { keyUp(key) }
        waitForIdle()
    }

    /** Focuses the Opacity slider of element `a` and presses Right without releasing it. */
    private fun ComposeUiTest.holdRight(f: Fixture) {
        onNodeWithTag(slider, useUnmergedTree = true).requestFocus()
        waitForIdle()
        onNodeWithTag(slider, useUnmergedTree = true).assertIsFocused()
        keyDown(Key.DirectionRight)
        assertEquals(0.81, f.opacity("a"), 1e-6, "the key moves the slider")
        assertTrue(f.store.hasOpenTransaction, "the edit is open while the key is down")
    }

    private fun assertOneSavedEdit(f: Fixture) {
        assertFalse(f.store.hasOpenTransaction, "no edit stays open")
        assertEquals(0.81, f.opacity("a"), 1e-6, "the edit is saved")
        assertEquals(1, f.store.undoHistoryLabels().size, "one undo step: ${f.store.undoHistoryLabels()}")
    }

    private fun assertNextEditIsAccepted(f: Fixture) {
        assertTrue(f.store.edit("Rename") { it.copy(title = "Next edit") }, "the store accepts the next edit")
        assertEquals("Next edit", f.store.document.title)
    }

    @Test
    fun `leaving the slider with Tab while the arrow is down ends the edit`() = runComposeUiTest {
        val f = mountInspector()
        holdRight(f)
        onRoot().performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        onNodeWithTag(slider, useUnmergedTree = true).assertIsNotFocused()
        assertOneSavedEdit(f)

        keyUp(Key.DirectionRight)
        assertOneSavedEdit(f)
        assertNextEditIsAccepted(f)
    }

    /** Compose keeps the focus on the slider while its window is inactive, so this is a path of its own. */
    @Test
    fun `leaving the window while the arrow is down ends the edit`() = runComposeUiTest {
        val f = mountInspector()
        holdRight(f)
        runOnIdle { window.isWindowFocused = false }
        waitForIdle()
        onNodeWithTag(slider, useUnmergedTree = true).assertIsFocused()
        assertOneSavedEdit(f)

        runOnIdle { window.isWindowFocused = true }
        waitForIdle()
        keyUp(Key.DirectionRight)
        assertOneSavedEdit(f)
        assertNextEditIsAccepted(f)
    }

    @Test
    fun `selecting another element while the arrow is down ends the edit of the first`() = runComposeUiTest {
        val f = mountInspector()
        holdRight(f)
        runOnIdle { f.controller.selectNode("b") }
        waitForIdle()
        assertOneSavedEdit(f)
        assertEquals(0.3, f.opacity("b"), 1e-6, "the second element keeps its value")

        // The key still repeats. If the slider kept the focus, it now moves the second element from its own value.
        onRoot().performKeyInput { advanceEventTime(700) }
        waitForIdle()
        keyUp(Key.DirectionRight)
        assertFalse(f.store.hasOpenTransaction, "the release ends the last edit")
        assertEquals(0.81, f.opacity("a"), 1e-6, "the first element is not edited again")
        assertTrue(f.opacity("b") in 0.29..0.7, "the second element does not get the value of the first: ${f.opacity("b")}")
        assertNextEditIsAccepted(f)
    }

    /** A guard: this also passed before the fix. */
    @Test
    fun `losing the focus after a cancelled key edit saves nothing`() = runComposeUiTest {
        val f = mountInspector()
        holdRight(f)
        runOnIdle { assertTrue(f.controller.cancelGesture(), "Esc rolls the open edit back") }
        waitForIdle()
        runOnIdle { elsewhere.requestFocus() }
        waitForIdle()
        keyUp(Key.DirectionRight)

        assertFalse(f.store.hasOpenTransaction)
        assertEquals(0.8, f.opacity("a"), 1e-6, "the cancelled value does not come back")
        assertEquals(emptyList(), f.store.undoHistoryLabels(), "the cancelled edit adds no undo step")
        assertNextEditIsAccepted(f)
    }

    /** A guard: this also passed before the fix. A drag ends at its release, wherever the focus is. */
    @Test
    fun `a drag goes on when the focus moves and stays one undo step`() = runComposeUiTest {
        val f = mountInspector()
        val node = onNodeWithTag(slider, useUnmergedTree = true)
        node.requestFocus()
        node.performTouchInput {
            down(Offset(width * 0.3f, height / 2f))
            repeat(4) { moveBy(Offset(width * 0.05f, 0f), delayMillis = 16L) }
        }
        waitForIdle()
        val before = f.opacity("a")
        assertTrue(f.store.hasOpenTransaction, "the drag is open")

        runOnIdle { elsewhere.requestFocus() }
        waitForIdle()
        node.assertIsNotFocused()
        assertTrue(f.store.hasOpenTransaction, "the drag is still open after the focus moved")

        node.performTouchInput {
            repeat(3) { moveBy(Offset(width * 0.05f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertNotEquals(before, f.opacity("a"), "the rest of the drag edits too")
        assertFalse(f.store.hasOpenTransaction)
        assertEquals(1, f.store.undoHistoryLabels().size, "one undo step: ${f.store.undoHistoryLabels()}")
        assertNextEditIsAccepted(f)
    }
}
