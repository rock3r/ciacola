package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * `⌥Tab` (`Ctrl+Tab`) in the in-place text editor types a tab that the session records, as `Enter`
 * does for a new line: it is saved when the session ends, and it is an undo step of its own.
 */
@OptIn(ExperimentalTestApi::class)
class InPlaceTabKeyTest {

    @Test
    fun escRightAfterATabKeepsItAsOneUndoStep() = runComposeUiTest {
        val controller = openEditor()
        typeTab()
        leave(controller)
        assertEquals("$TEXT\t", controller.text())

        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(TEXT, controller.text())
        assertFalse(controller.store.canUndo, "the tab made exactly one undo step")
    }

    @Test
    fun aTabReplacesTheSelectedWord() = runComposeUiTest {
        val controller = openEditor()
        select(4, 7)
        typeTab()
        leave(controller)
        assertEquals("one \t six", controller.text())
    }

    @Test
    fun aTabBetweenTwoEditsKeepsTheFormatTheDelayAndTheMarkBetweenThem() = runComposeUiTest {
        val controller = openEditor()
        select(0)
        type("A ")
        typeTab()
        select(TEXT.length + 3)
        type("!")
        leave(controller)

        assertEquals("A \tone two six!", controller.text())
        val payload = controller.payload()
        val bold = (payload.value as? RichTextValue.Runs)?.runs?.filter { it.weight == 700 }?.map { it.text }
        assertEquals(listOf("two"), bold, "the word between the edits stays bold")
        assertEquals(240, payload.morph?.stagger?.manual?.get("two#0"), "its manual delay stays")
        val mark = controller.store.document.slides.first().nodes.firstNotNullOf { it.mark }
        assertEquals(MarkPayload(anchor = HEADLINE, start = 7, end = 10), mark, "the mark stays on it")
    }

    @Test
    fun eachTabIsItsOwnUndoStepInTheSessionAndAfterIt() = runComposeUiTest {
        val controller = openEditor()
        type("a")
        typeTab()
        typeTab()
        type("b")
        assertEquals("${TEXT}a\t\tb", controller.text(), "the stage shows each tab")

        undoInSession()
        assertEquals("${TEXT}a\t\t", controller.text(), "the text after the tabs is a step")
        undoInSession()
        assertEquals("${TEXT}a\t", controller.text(), "the last tab is a step")
        assertEquals(HEADLINE, controller.inlineEditingNodeId, "undo keeps the session open")

        leave(controller)
        assertEquals("${TEXT}a\t", controller.text())
        for (expected in listOf("${TEXT}a", TEXT)) {
            runOnIdle { controller.performUndo() }
            waitForIdle()
            assertEquals(expected, controller.text())
        }
        assertFalse(controller.store.canUndo, "the session left one step for the typing and one for the tab")
    }

    private fun DocumentElementInspectorController.payload(): TextPayload =
        store.document.slides.first().nodes.first { it.id == HEADLINE }.text!!

    private fun DocumentElementInspectorController.text(): String = payload().value.plainText

    private fun ComposeUiTest.select(start: Int, end: Int = start) {
        onNodeWithTag(FIELD).performTextInputSelection(TextRange(start, end))
        waitForIdle()
    }

    private fun ComposeUiTest.type(text: String) {
        onNodeWithTag(FIELD).performTextInput(text)
        waitForIdle()
    }

    /** Presses the key that types a tab, as the keymap of this system has it. */
    private fun ComposeUiTest.typeTab() {
        val stroke = assertNotNull(StudioKeymap.Default.strokeFor(StudioActions.InsertTabCharacter))
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(if (stroke.alt) Key.AltLeft else Key.CtrlLeft) { pressKey(Key.Tab) } }
        waitForIdle()
    }

    private fun ComposeUiTest.undoInSession() {
        onNodeWithTag(FIELD).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
    }

    private fun ComposeUiTest.leave(controller: DocumentElementInspectorController) {
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "Esc ends the session")
    }

    /** Opens the editor on [TEXT], with "two" bold, marked and with a delay of its own. The caret is at the end. */
    private fun ComposeUiTest.openEditor(): DocumentElementInspectorController {
        val headline = NodeSpec(
            id = HEADLINE,
            frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 80.0),
            text = TextPayload(
                value = RichTextValue.Runs(listOf(TextRun("one "), TextRun("two", weight = 700), TextRun(" six"))),
                morph = TextMorphSpec(by = MorphBy.Word, stagger = Stagger(manual = mapOf("two#0" to 240))),
            ),
        )
        val document = DeckDocument(
            id = "tab-key",
            title = "Tab key",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(headline, NodeSpec(id = "s1:mark", mark = MarkPayload(anchor = HEADLINE, start = 4, end = 7))),
                ),
            ),
        )
        val controller = DocumentElementInspectorController(DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f, onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode(HEADLINE) }
        waitForIdle()
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(HEADLINE, controller.inlineEditingNodeId, "Enter opens the editor")
        return controller
    }

    private companion object {
        const val TEXT = "one two six"
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
    }
}
