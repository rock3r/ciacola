@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The stage's Enter binding under a window's shortcut root, as production wires it. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class StudioStageBindingsTest {
    @Test
    fun anEditClosedWithoutEnterDoesNotSwallowTheNextEnter() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var element: DocumentElementInspectorController
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        setContent {
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            element = remember { DocumentElementInspectorController(store = store, specimens = specimens) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    elementController = element,
                    themeController = DocumentThemeInspectorController(store = store),
                    timelineController = timelineController,
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                ).apply { isStageFocusedProvider = { true } }
            }
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(900.dp, 600.dp)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .studioCommandBindings(workspace)
                        .studioStageBindings(workspace)
                        .focusRequester(stageFocus)
                        .focusable()
                        .testTag("stage"),
                )
            }
        }
        waitForIdle()
        val textNode = store.document.slides.first().nodes.first { it.text != null }
        runOnIdle {
            element.selectNode(textNode.id)
            stageFocus.requestFocus()
        }
        waitForIdle()

        // Enter opens the editor, which guards against that press's repeats until its release.
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(textNode.id, element.inlineEditingNodeId)
        assertTrue(element.swallowNextEnterKeyUp, "the editor swallows the opening Enter's repeats")
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        waitForIdle()
        runOnIdle { element.swallowNextEnterKeyUp = false }

        // The edit ends without Enter (Esc or a click), so the next Enter press edits again.
        runOnIdle { element.cancelInlineTextEdit() }
        waitForIdle()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNode.id, element.inlineEditingNodeId, "the first Enter after the edit is not swallowed")
    }
}
