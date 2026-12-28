package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deck marks from the floating text toolbar (#162, phase 4): a highlight, an underline mark, a
 * strike mark or a box over the selection, each toggle one undo step, marks that stay on their
 * characters while typing continues, and the same toggles on a selected text element.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class StageTextMarksTest {

    private fun controller(text: String = "Initial world", steps: Int = 1): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "text-marks",
            title = "Text marks",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(steps) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(id = HEADLINE, frame = FrameSpec(x = 120.0, y = 300.0, w = 900.0, h = 80.0), text = TextPayload(value = RichTextValue.Plain(text))),
                    ),
                ),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
    }

    private fun DocumentElementInspectorController.marks(): List<MarkPayload> = store.document.slides.first().nodes.mapNotNull { it.mark }

    private fun DocumentElementInspectorController.headlineText(): String =
        (store.document.slides.first().nodes.first { it.id == HEADLINE }.text!!.value).plainText

    private fun ComposeUiTest.showStage(controller: DocumentElementInspectorController) {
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
    }

    private fun ComposeUiTest.openEditor(controller: DocumentElementInspectorController) {
        showStage(controller)
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(HEADLINE, controller.inlineEditingNodeId)
    }

    private fun ComposeUiTest.keys(tag: String = FIELD, block: KeyInjectionScope.() -> Unit) {
        onNodeWithTag(tag).performKeyInput(block)
        waitForIdle()
    }

    private fun ComposeUiTest.select(start: Int, end: Int) {
        onNodeWithTag(FIELD).performTextInputSelection(TextRange(start, end))
        waitForIdle()
    }

    private fun ComposeUiTest.type(text: String) {
        onNodeWithTag(FIELD).performTextInput(text)
        waitForIdle()
    }

    /** Opens the toolbar's Marks menu with a click and toggles [style] in it. */
    private fun ComposeUiTest.toggleFromMenu(style: String) {
        onNodeWithTag("$TOOLBAR-marks").performClick()
        waitForIdle()
        onNodeWithTag("$TOOLBAR-marks-popup").assertExists()
        onNodeWithTag("$TOOLBAR-mark-choice-$style", useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun aHighlightOfALaterStepIsNotTurnedOffFromTheFirstOne() {
        val c = controller(steps = 2)
        c.selectNode(HEADLINE)
        c.selectLocation("s1", 1)
        assertTrue(StageTextMarks.toggleBlock(c, MarkStyles.HIGHLIGHTER))
        val later = c.store.document.slides.first().nodes.single { it.mark != null }

        c.selectLocation("s1", 0)
        c.selectNode(HEADLINE)
        assertFalse(StageTextMarks.isOn(c, HEADLINE, MarkStyles.HIGHLIGHTER, 0, 0), "nothing is highlighted on the first step")
        assertTrue(StageTextMarks.toggleBlock(c, MarkStyles.HIGHLIGHTER))
        val marks = c.store.document.slides.first().nodes.filter { it.mark != null }
        assertEquals(2, marks.size, "the first step gets a highlight of its own")
        assertTrue(later in marks, "the one of the later step stays")
        assertTrue(StageTextMarks.isOn(c, HEADLINE, MarkStyles.HIGHLIGHTER, 0, 0))
    }

    @Test
    fun aHighlightOfALaterStepIsNotTurnedOffWhileTheTextIsEditedOnTheFirstOne() = runComposeUiTest {
        val c = controller(steps = 2)
        c.selectNode(HEADLINE)
        c.selectLocation("s1", 1)
        StageTextMarks.toggleBlock(c, MarkStyles.HIGHLIGHTER)
        c.selectLocation("s1", 0)
        openEditor(c)
        select(0, 7)
        toggleFromMenu(MarkStyles.HIGHLIGHTER)
        keys { pressKey(Key.Escape) }
        assertEquals(setOf(0 to null, 0 to 7), c.marks().map { it.start to it.end }.toSet())
    }

    private fun ComposeUiTest.leaveAndCountUndoSteps(controller: DocumentElementInspectorController): Int {
        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        var steps = 0
        while (controller.store.canUndo) {
            runOnIdle { controller.performUndo() }
            waitForIdle()
            steps++
        }
        return steps
    }

    private fun markOn(controller: DocumentElementInspectorController, style: String) = StageTextToolbars.of(controller)!!.markOn(style)

    @Test
    fun aMarkFromTheToolbarCoversTheSelectionAndTheEditGoesOn() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        toggleFromMenu(MarkStyles.HIGHLIGHTER)
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 0, end = 7)), controller.marks(), "the stage shows the mark while editing")
        assertEquals(HEADLINE, controller.inlineEditingNodeId, "a mark keeps the edit open")
        onNodeWithTag(FIELD).assertIsFocused()
        assertTrue(markOn(controller, MarkStyles.HIGHLIGHTER))
        assertFalse(markOn(controller, MarkStyles.BOX))

        // Each style is its own mark.
        toggleFromMenu(MarkStyles.BOX)
        assertEquals(setOf(null, MarkStyles.BOX), controller.marks().map { it.style }.toSet())
        assertEquals(2, leaveAndCountUndoSteps(controller), "each toggle is one undo step")
        assertEquals(emptyList(), controller.marks())
    }

    @Test
    fun typingBeforeInsideAndAfterAMarkKeepsItOnItsCharacters() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(8, 13)
        toggleFromMenu(MarkStyles.UNDERLINE)
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 8, end = 13, style = MarkStyles.UNDERLINE)), controller.marks())

        select(0, 0)
        type("An ") // Before: the mark moves right.
        select(13, 13)
        type("o") // Inside: the mark grows.
        select(10, 10)
        type("!") // Before again, between the words.
        assertEquals("An Initial! woorld", controller.headlineText())
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 12, end = 18, style = MarkStyles.UNDERLINE)), controller.marks())

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals("An Initial! woorld", controller.headlineText())
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 12, end = 18, style = MarkStyles.UNDERLINE)), controller.marks(), "the saved mark is where the stage showed it")
    }

    @Test
    fun aClosedMarkStaysOnItsWordWhenTextIsTypedAfterIt() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        toggleFromMenu(MarkStyles.STRIKE)
        select(13, 13)
        type(" again")
        select(7, 7)
        type("s") // Right at the mark's end: the new text stays outside it.
        assertEquals("Initials world again", controller.headlineText())
        keys { pressKey(Key.Escape) }
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 0, end = 7, style = MarkStyles.STRIKE)), controller.marks())
        assertEquals(3, run {
            var steps = 0
            while (controller.store.canUndo) {
                runOnIdle { controller.performUndo() }
                waitForIdle()
                steps++
            }
            steps
        }, "the mark, then each typing burst")
        assertEquals(emptyList(), controller.marks())
        assertEquals("Initial world", controller.headlineText())
    }

    @Test
    fun aMarkOnTheLastWordStaysOnItWhenTypingGoesOnAfterIt() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(8, 13)
        toggleFromMenu(MarkStyles.HIGHLIGHTER)
        keys { pressKey(Key.MoveEnd) }
        type(" again")
        assertEquals("Initial world again", controller.headlineText())
        val onTheWord = listOf(MarkPayload(anchor = HEADLINE, start = 8, end = 13))
        assertEquals(onTheWord, controller.marks(), "the stage shows the highlight on the word only")

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals("Initial world again", controller.headlineText())
        assertEquals(onTheWord, controller.marks())
    }

    @Test
    fun aMarkOverRetypedWordsIsSavedAsTheStageShowedIt() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        toggleFromMenu(MarkStyles.STRIKE)
        select(0, 7)
        type("Open")
        keys { pressKey(Key.Enter) } // A new line is its own undo step, as is the text after it.
        type("ing")
        assertEquals("Open\ning world", controller.headlineText())
        val shown = listOf(MarkPayload(anchor = HEADLINE, start = 0, end = 8, style = MarkStyles.STRIKE))
        assertEquals(shown, controller.marks())

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals("Open\ning world", controller.headlineText())
        assertEquals(shown, controller.marks())
    }

    @Test
    fun undoInsideTheSessionTakesBackTheMarkAndToggleOffRemovesIt() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        toggleFromMenu(MarkStyles.HIGHLIGHTER)
        assertEquals(1, controller.marks().size)
        keys { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        assertEquals(emptyList(), controller.marks(), "⌘Z takes back the mark and nothing else")
        assertEquals("Initial world", controller.headlineText())
        keys { withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } } }
        assertEquals(1, controller.marks().size, "⇧⌘Z brings it back")

        // Off: a selection that touches part of the mark removes the whole mark.
        select(3, 9)
        assertTrue(markOn(controller, MarkStyles.HIGHLIGHTER))
        toggleFromMenu(MarkStyles.HIGHLIGHTER)
        assertEquals(emptyList(), controller.marks())
        assertEquals(2, leaveAndCountUndoSteps(controller), "on and off: one step each")
    }

    @Test
    fun theHighlightKeyTogglesAMarkInsideTheSession() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(8, 13)
        keys { withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { withKeyDown(Key.AltLeft) { pressKey(Key.H) } } } }
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 8, end = 13)), controller.marks())
        assertEquals(HEADLINE, controller.inlineEditingNodeId, "the key keeps the edit open")
        keys { withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { withKeyDown(Key.AltLeft) { pressKey(Key.H) } } } }
        assertEquals(emptyList(), controller.marks(), "the same key turns it off")
    }

    @Test
    fun aSelectedTextElementTogglesAMarkOverItsWholeTextAsOneUndoStep() = runComposeUiTest {
        val controller = controller()
        showStage(controller)
        onNodeWithTag(STAGE).requestFocus()
        toggleFromMenu(MarkStyles.BOX)
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 0, end = null, style = MarkStyles.BOX)), controller.marks())
        assertNull(controller.inlineEditingNodeId)
        assertTrue(markOn(controller, MarkStyles.BOX))
        toggleFromMenu(MarkStyles.BOX)
        assertEquals(emptyList(), controller.marks())
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(1, controller.marks().size, "one undo brings the box back")
    }

    @Test
    fun theMarksMenuIsReachedWithTheArrowKeysInTheToolbar() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        keys { withKeyDown(Key.AltLeft) { pressKey(Key.F10) } }
        onNodeWithTag(TOOLBAR).assertIsFocused()
        keys(TOOLBAR) { pressKey(Key.MoveEnd) }
        keys(TOOLBAR) { pressKey(Key.Enter) }
        onNodeWithTag("$TOOLBAR-marks-popup").assertExists()
        onNodeWithTag("$TOOLBAR-mark-choice-${MarkStyles.STRIKE}", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 0, end = 7, style = MarkStyles.STRIKE)), controller.marks())
        assertEquals(HEADLINE, controller.inlineEditingNodeId)
    }

    @Test
    fun theMarksMenuTellsScreenReadersWhichMarksAreOn() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        select(0, 7)
        toggleFromMenu(MarkStyles.HIGHLIGHTER)

        onNodeWithTag("$TOOLBAR-marks").performClick()
        waitForIdle()
        // The menu item is the selectable node that holds the label.
        fun item(style: String) = onNode(isSelectable() and hasAnyDescendant(hasTestTag("$TOOLBAR-mark-choice-$style")), useUnmergedTree = true)
        item(MarkStyles.HIGHLIGHTER).assertIsSelected()
        item(MarkStyles.BOX).assertIsNotSelected()
    }

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
        const val TOOLBAR = "ciacola-text-toolbar"
    }
}
