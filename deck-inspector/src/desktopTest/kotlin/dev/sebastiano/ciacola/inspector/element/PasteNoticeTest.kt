package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A connector or a text mark cannot be pasted without what it belongs to, and the stage then says so. */
@OptIn(ExperimentalTestApi::class)
class PasteNoticeTest {

    @AfterTest
    fun tearDown() = DocumentElementArrangeOps.clearNodeClipboardForTests()

    private fun box(id: String, x: Double) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = 600.0, w = 200.0, h = 120.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    private val controller = DocumentElementInspectorController(
        DeckDocumentStore(
            DeckDocument(
                id = "paste-notice",
                defaultTheme = "dark",
                themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
                slides = listOf(
                    SlideSpec(
                        id = "from",
                        beats = listOf(BeatSpec()),
                        nodes = listOf(
                            box("a", 100.0),
                            box("b", 900.0),
                            NodeSpec(id = "arrow", connector = ConnectorPayload(from = "a", to = "b")),
                            NodeSpec(
                                id = "title",
                                frame = FrameSpec(x = 100.0, y = 300.0, w = 400.0, h = 80.0),
                                text = TextPayload(RichTextValue.Plain("Hello world")),
                            ),
                            NodeSpec(id = "glow", mark = MarkPayload(anchor = "title", start = 0, end = 5)),
                        ),
                    ),
                    SlideSpec(id = "to", beats = listOf(BeatSpec()), nodes = listOf(box("there", 500.0))),
                    SlideSpec(id = "back", beats = listOf(BeatSpec()), reprise = "from"),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private fun ComposeUiTest.mountStage() {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f) {
                        Box(Modifier.fillMaxSize().focusable().testTag("test-stage-root"))
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.copyAndPasteOnTheOtherSlide(vararg ids: String, slideId: String = "to") {
        runOnIdle {
            controller.selectLocation("from", 0)
            controller.selectNodes(ids.toSet())
            DocumentElementArrangeOps.copySelectedNodes(controller)
            controller.selectLocation(slideId, 0)
        }
        onNodeWithTag("test-stage-root").requestFocus()
        onNodeWithTag("test-stage-root").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.V) } }
        waitForIdle()
    }

    private fun elementsOnTheOtherSlide() = controller.store.document.slides.first { it.id == "to" }.nodes.size

    @Test
    fun aConnectorOrMarkThatCannotBePastedIsNamedUntilTheNextSelectionOrEdit() = runComposeUiTest {
        mountStage()
        copyAndPasteOnTheOtherSlide("arrow")
        onNodeWithText("Connector not pasted: its elements are not on this slide.").assertIsDisplayed()
        assertEquals(1, elementsOnTheOtherSlide())

        runOnIdle { controller.selectNode("there") }
        waitForIdle()
        onNodeWithTag(NOTICE).assertDoesNotExist()

        copyAndPasteOnTheOtherSlide("glow")
        onNodeWithText("Highlight not pasted: its text is not on this slide.").assertIsDisplayed()
        runOnIdle { controller.store.edit("Rename") { it.copy(title = "Renamed") } }
        waitForIdle()
        onNodeWithTag(NOTICE).assertDoesNotExist()
    }

    @Test
    fun aPasteThatLeavesSomeElementsOutNamesOnlyThose() = runComposeUiTest {
        mountStage()
        copyAndPasteOnTheOtherSlide("a", "arrow", "glow")
        assertEquals(2, elementsOnTheOtherSlide(), "the box arrives")
        onNodeWithText("Connector and highlight not pasted: their elements are not on this slide.").assertIsDisplayed()
        assertEquals("Paste element", controller.store.undoLabel, "Undo counts what arrived")
    }

    @Test
    fun aPasteOnASlideThatShowsItsHubSaysWhyNothingArrives() = runComposeUiTest {
        mountStage()
        copyAndPasteOnTheOtherSlide("a", slideId = "back")
        onNodeWithText("Nothing pasted: this slide shows the elements of its hub.").assertIsDisplayed()
    }

    @Test
    fun aPasteOfElementsWithTheirConnectorAndMarkSaysNothing() = runComposeUiTest {
        mountStage()
        // The highlight is not selected: it comes along with its text.
        copyAndPasteOnTheOtherSlide("a", "b", "arrow", "title")
        assertEquals(6, elementsOnTheOtherSlide())
        onNodeWithTag(NOTICE).assertDoesNotExist()
    }

    @Test
    fun anElementCopiedBeforeAnotherProgramChangesTheDeckIdIsPasted() = runComposeUiTest {
        mountStage()
        runOnIdle {
            controller.selectLocation("from", 0)
            controller.selectNodes(setOf("a"))
        }
        onNodeWithTag("test-stage-root").requestFocus()
        onNodeWithTag("test-stage-root").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.C) } }
        waitForIdle()
        runOnIdle {
            controller.store.applyExternalChange(controller.store.document.copy(id = "renamed-deck"))
            controller.selectLocation("to", 0)
        }
        onNodeWithTag("test-stage-root").performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.V) } }
        waitForIdle()
        assertEquals(2, elementsOnTheOtherSlide(), "the copied box arrives")
    }

    private companion object {
        const val NOTICE = "ciacola-stage-paste-notice"
    }
}
