@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.withKeyDown
import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.ui.AuthoringTextInputFocusTracker
import dev.sebastiano.ciacola.ui.LocalAuthoringTextInputTracker
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlin.test.assertNull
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

        // Enter opens the editor. The editor is drawn in this window, so the window sees the release.
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(textNode.id, element.inlineEditingNodeId)
        assertTrue(element.swallowNextEnterKeyUp, "the editor guards against the opening Enter's repeats")
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        waitForIdle()

        // The edit ends without Enter (Esc or a click), so the next Enter press edits again.
        runOnIdle { element.cancelInlineTextEdit() }
        waitForIdle()
        onNodeWithTag("stage").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(textNode.id, element.inlineEditingNodeId, "the first Enter after the edit is not swallowed")
    }

    @Test
    fun primaryArrowsStepOneSlideInEditOnlyAndNeverFromATextFieldOrWhilePresenting() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        val tracker = AuthoringTextInputFocusTracker()
        lateinit var element: DocumentElementInspectorController
        lateinit var workspace: StudioWorkspaceController
        val steps = mutableListOf<Int>()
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
                    isTextInputActiveProvider = { tracker.hasFocusedTextInput },
                ).apply { isStageFocusedProvider = { true } }
            }
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            var text by remember { mutableStateOf("notes") }
            CompositionLocalProvider(LocalAuthoringTextInputTracker provides tracker) {
                StudioShortcutRoot(rememberStudioShortcutHost(workspace.keymap), Modifier.size(900.dp, 600.dp)) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .studioCommandBindings(workspace)
                            .studioStageBindings(workspace, onStepSlide = { steps += it }),
                    ) {
                        Box(Modifier.size(600.dp, 300.dp).focusRequester(stageFocus).focusable().testTag("stage"))
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            modifier = Modifier.trackAuthoringTextInputFocus().testTag("field"),
                        )
                    }
                }
            }
        }
        waitForIdle()
        fun press(tag: String, key: Key) {
            onNodeWithTag(tag).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(key) } }
            waitForIdle()
        }
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
        assertTrue(workspace.isStudioOpen, "the docked timeline opens Studio")

        press("stage", Key.DirectionDown)
        press("stage", Key.DirectionUp)
        assertEquals(listOf(1, -1), steps, "one slide forward, then one back, from the stage in Edit mode")

        onNodeWithTag("field").requestFocus()
        waitForIdle()
        press("field", Key.DirectionDown)
        assertEquals(listOf(1, -1), steps, "a focused text field keeps its own primary arrows")

        runOnIdle {
            workspace.switchMode(StudioMode.Present)
            stageFocus.requestFocus()
        }
        waitForIdle()
        press("stage", Key.DirectionDown)
        assertEquals(listOf(1, -1), steps, "presenting keeps its own navigation keys")
    }

    @Test
    fun slideStepTargetsTheFirstBuildStepAndStopsAtEitherEnd() {
        assertEquals(Storyboard.Index(3, 0), slideStepTarget(Storyboard.Index(2, 4), +1, sceneCount = 5))
        assertEquals(Storyboard.Index(1, 0), slideStepTarget(Storyboard.Index(2, 4), -1, sceneCount = 5))
        assertNull(slideStepTarget(Storyboard.Index(4, 0), +1, sceneCount = 5))
        assertNull(slideStepTarget(Storyboard.Index(0, 2), -1, sceneCount = 5))
    }
}
