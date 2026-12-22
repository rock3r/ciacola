package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The Design pane's `Esc` binding is enabled only while it has something to cancel. Once a gesture
 * ends and the selection is cleared, `Esc` must reach the next binding of the chain. Each press takes
 * one step, however long it is held.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class, InternalComposeUiApi::class)
class ElementInspectorEscapeChainTest {

    @Test
    fun escapeReachesTheOuterBindingAfterAGestureEndsAndTheSelectionClears() = runComposeUiTest {
        val store = DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store).apply {
            selectLocation("s1", 0)
            selectNode("a")
        }
        var outerCancels = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 1000.dp).shortcut(StudioActions.Cancel) { outerCancels++ }) {
                    DocumentElementInspectorUi(controller = controller, onCopyText = { true })
                }
            }
        }
        waitForIdle()

        // A gesture runs while the pane is shown, so the pane evaluates its Esc state mid-gesture.
        runOnIdle { check(controller.beginGesture("Drag")) }
        waitForIdle()
        runOnIdle { controller.commitGesture() }
        waitForIdle()
        runOnIdle { controller.selectNode(null) }
        waitForIdle()
        assertNull(controller.selectedNodeId)

        val list = onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        list.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(1, outerCancels, "with nothing to cancel, the Design pane lets Esc through")
    }

    @Test
    fun aHeldEscapeCancelsTheGestureAndKeepsTheSelection() = runComposeUiTest {
        val controller = selectedController()
        showPaneWithLayersFocused(controller) {}
        runOnIdle { check(controller.beginGesture("Drag")) }
        waitForIdle()
        assertTrue(controller.hasActiveTransaction, "precondition: a gesture is in progress")

        // One physical press, held: the key-down, the auto-repeats, then the key-up.
        escape(KeyEventType.KeyDown)
        assertFalse(controller.hasActiveTransaction, "the press cancels the gesture")
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertEquals("a", controller.selectedNodeId, "the held Esc keeps the selection")
        escape(KeyEventType.KeyUp)

        escape(KeyEventType.KeyDown)
        assertNull(controller.selectedNodeId, "a second press clears the selection")
        escape(KeyEventType.KeyUp)
    }

    @Test
    fun aHeldEscapeThatClearsTheSelectionDoesNotReachTheOuterBinding() = runComposeUiTest {
        val controller = selectedController()
        var outerCancels = 0
        showPaneWithLayersFocused(controller) { outerCancels++ }

        escape(KeyEventType.KeyDown)
        assertNull(controller.selectedNodeId, "the press clears the selection")
        repeat(3) { escape(KeyEventType.KeyDown) }
        assertEquals(0, outerCancels, "the auto-repeats of that press stay with it")
        escape(KeyEventType.KeyUp)

        escape(KeyEventType.KeyDown)
        assertEquals(1, outerCancels, "a new press goes on down the chain")
        escape(KeyEventType.KeyUp)
    }

    private fun selectedController(): DocumentElementInspectorController =
        DocumentElementInspectorController(DeckDocumentStore(arrangeTestDocument(), initialLoad = DeckLoadState.Loaded)).apply {
            selectLocation("s1", 0)
            selectNode("a")
        }

    /** The Design pane with its Layers list focused. [onOuterCancel] stands in for the next step of Studio's Escape chain. */
    private fun ComposeUiTest.showPaneWithLayersFocused(
        controller: DocumentElementInspectorController,
        onOuterCancel: () -> Unit,
    ) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(
                    Modifier
                        .size(380.dp, 1000.dp)
                        .shortcut(
                            StudioActions.Cancel,
                            repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease,
                            onInvoke = onOuterCancel,
                        ),
                ) {
                    DocumentElementInspectorUi(controller = controller, onCopyText = { true })
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-layers-list", useUnmergedTree = true).requestFocus()
        waitForIdle()
    }

    /** Sends one `Esc` event of a held press to the focused node. */
    private fun ComposeUiTest.escape(type: KeyEventType) {
        onRoot().performKeyPress(KeyEvent(Key.Escape, type))
        waitForIdle()
    }
}
