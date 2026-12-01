package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeysDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals

/** `Ctrl/Cmd+Shift+B` adds a Build Step at the end of the presented slide (#145). */
@OptIn(ExperimentalTestApi::class)
class AddBuildStepChordTest {
    @Test
    fun ctrlShiftBAddsOneBuildStepToThePresentedSlide() = runComposeUiTest {
        val store = createLoadedTestDeckStore()
        val specimens = AllDocumentDecks.foundation.specimens
        lateinit var workspace: StudioWorkspaceController
        val stageFocus = FocusRequester()
        val slideId = store.document.slides.first().id
        setContent {
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = DocumentTimelineController(store = store, specimens = specimens),
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    keymap = StudioKeymap(isMac = false),
                )
            }
            Box(Modifier.size(800.dp, 500.dp).onPreviewKeyEvent { workspace.handleStudioPreviewKey(it) }) {
                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("stage"))
            }
        }
        runOnIdle {
            workspace.timelineController.updatePresentedLocation(slideId, sceneIndex = 0, beatIndex = 0)
            stageFocus.requestFocus()
        }
        waitForIdle()
        fun steps() = store.document.slides.first { it.id == slideId }.beats.size
        val before = steps()

        onNodeWithTag("stage").performKeyInput { withKeysDown(listOf(Key.CtrlLeft, Key.ShiftLeft)) { pressKey(Key.B) } }
        waitForIdle()
        assertEquals(before + 1, steps())

        runOnIdle { workspace.undo() }
        assertEquals(before, steps(), "one undo step")
    }
}
