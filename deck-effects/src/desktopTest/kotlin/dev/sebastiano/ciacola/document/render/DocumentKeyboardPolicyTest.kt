package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.SceneMode
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How `"interactive": "keyboard"` specimens gain and lose keyboard capture by click and by slide
 * change. The keys themselves are keymap bindings of the Story window, tested in the `deck` module.
 */
@OptIn(ExperimentalTestApi::class)
class DocumentKeyboardPolicyTest {

    @Test
    fun changingSlideExitsCapture() {
        val controller = DocumentKeyboardCaptureController()
        controller.enterInteractive("s1", "kb-node")
        controller.onActiveSlideChanged("s1")
        assertTrue(controller.isCaptured, "Staying on same slide must keep capture active")
        controller.onActiveSlideChanged("s2")
        assertFalse(controller.isCaptured, "Changing slide must auto-exit capture")
    }

    @Test
    fun aClickCapturesInPresentModeAndSelectsInEditMode() = runDesktopComposeUiTest(width = 480, height = 300) {
        val controller = DocumentKeyboardCaptureController()
        val registry = deckSpecimens { specimen("kb.form") { content { Box(Modifier.fillMaxSize()) } } }
        val doc = DeckDocument(
            id = "kb-policy-test",
            stage = compactStage(480, 300),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "kb-spec",
                            frame = FrameSpec(x = 20.0, y = 20.0, w = 220.0, h = 180.0),
                            interactive = "keyboard",
                            specimen = SpecimenPayload(ref = "kb.form"),
                        ),
                    ),
                ),
            ),
        )
        val session = RenderSession.forPresent(documentProvider = { doc })
        var editMode by mutableStateOf(false)
        val selectedNodes = mutableListOf<Pair<String, String>>()
        setContent {
            val storyboard = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(
                    baseDensity = 1f,
                    specimens = registry,
                    isEditMode = editMode,
                    keyboardController = controller,
                    onNodeClick = { slide, node -> selectedNodes += slide to node },
                    fontsDir = bundledFontsDirPath(),
                ),
            )
            Easel(rememberAnimatic(storyboard = { storyboard }), mode = SceneMode.Preview)
        }
        waitForIdle()

        onNodeWithTag("doc-node-kb-spec").performClick()
        waitForIdle()
        assertTrue(controller.isCaptured, "Present-mode click must enter capture")

        runOnIdle {
            controller.exitInteractive()
            selectedNodes.clear()
            editMode = true
        }
        waitForIdle()
        onNodeWithTag("doc-node-kb-spec").performClick()
        waitForIdle()
        assertFalse(controller.isCaptured, "Edit-mode single click must select node, not enter capture")
        assertEquals(listOf("s1" to "kb-spec"), selectedNodes.distinct(), "Edit-mode click must report node selection")
    }
}
