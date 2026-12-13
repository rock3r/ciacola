package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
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
import kotlin.test.assertNull
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The Design pane's `Esc` binding is enabled only while it has something to cancel. Once a gesture
 * ends and the selection is cleared, `Esc` must reach the next binding of the chain.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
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
}
