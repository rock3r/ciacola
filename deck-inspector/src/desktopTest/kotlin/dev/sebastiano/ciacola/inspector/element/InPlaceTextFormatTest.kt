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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.ConflictInfo
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Format edits while editing text on the stage (#162, phase 2): `⌘B`, `⌘I` and `⌘U` on the selected
 * characters, the pending style at a collapsed caret, the session's own undo history, and how the
 * session lands in the document: each action is its own undo step, during the session and after it.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class InPlaceTextFormatTest {

    private fun controller(
        beats: Int = 1,
        beat: Int = 0,
        value: RichTextValue = RichTextValue.Plain("Initial"),
        axes: Map<String, Double> = emptyMap(),
    ): DocumentElementInspectorController {
        val doc = DeckDocument(
            id = "in-place-format",
            title = "In-place format",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(beats) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(
                            id = "s1:headline",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 420.0, h = 80.0),
                            text = TextPayload(value = value, axes = axes),
                        ),
                    ),
                ),
            ),
        )
        return DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", beat) }
    }

    private fun DocumentElementInspectorController.headline(beat: Int = 0): TextPayload {
        val node = store.document.slides.first().nodes.first { it.id == "s1:headline" }
        return JsonMergePatch.resolveNodeAtBeat(node, beat).text!!
    }

    private fun ComposeUiTest.openEditor(controller: DocumentElementInspectorController) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("test-stage-root"))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("s1:headline") }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
        onNodeWithTag(FIELD).assertIsFocused()
    }

    private fun ComposeUiTest.keys(block: KeyInjectionScope.() -> Unit) {
        onNodeWithTag(FIELD).performKeyInput(block)
        waitForIdle()
    }

    private fun KeyInjectionScope.primary(key: Key, shift: Boolean = false) = withKeyDown(PrimaryModifierKey) {
        if (shift) withKeyDown(Key.ShiftLeft) { pressKey(key) } else pressKey(key)
    }

    /** Selects the last [count] characters, from a caret at the end. */
    private fun KeyInjectionScope.selectBack(count: Int) = withKeyDown(Key.ShiftLeft) { repeat(count) { pressKey(Key.DirectionLeft) } }

    @Test
    fun boldOnTheSelectedCharactersShowsOnTheStageAndEachActionIsItsOwnUndoStep() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        onNodeWithTag(FIELD).performTextInput(" world")
        waitForIdle()
        keys { selectBack(5) }
        keys { primary(Key.B) }

        val expected = RichTextValue.Runs(listOf(TextRun(text = "Initial "), TextRun(text = "world", weight = 700)))
        assertEquals(expected, controller.headline().value, "the stage shows the bold characters while editing")
        assertTrue(controller.store.hasOpenTransaction, "nothing reaches the history while editing")

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals(expected, controller.headline().value, "Esc keeps the text and its formatting")

        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(RichTextValue.Plain("Initial world"), controller.headline().value, "the first undo takes back the bold")
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "the next undo takes back the typing")
        assertFalse(controller.store.canUndo, "the session made exactly two undo steps")
    }

    @Test
    fun formatTypeFormatThenLeaveUndoesOneActionAtATimeAndRedoes() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        val start = controller.headline()
        keys { selectBack(3) }
        keys { primary(Key.B) }
        val bold = controller.headline()
        keys { pressKey(Key.MoveEnd) }
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        val typed = controller.headline()
        keys { selectBack(1) }
        keys { primary(Key.I) }
        val italic = controller.headline()
        assertEquals("Initial!", italic.value.plainText)
        assertEquals(4, setOf(start, bold, typed, italic).size, "each action changed the text")

        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals(italic, controller.headline(), "Esc keeps every change")

        for ((expected, what) in listOf(typed to "the italic", bold to "the typing", start to "the bold")) {
            runOnIdle { controller.performUndo() }
            waitForIdle()
            assertEquals(expected, controller.headline(), "undo takes back $what")
        }
        assertFalse(controller.store.canUndo, "three actions, three undo steps")

        for (expected in listOf(bold, typed, italic)) {
            runOnIdle { controller.performRedo() }
            waitForIdle()
            assertEquals(expected, controller.headline(), "redo puts the actions back in order")
        }
    }

    @Test
    fun undoInsideTheSessionTakesBackTheFormatThenTheTypingAndRedoPutsThemBack() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        onNodeWithTag(FIELD).performTextInput(" world")
        waitForIdle()
        keys { selectBack(5) }
        keys { primary(Key.I) }
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Initial "), TextRun(text = "world", italic = true))), controller.headline().value)

        keys { primary(Key.Z) }
        assertEquals(RichTextValue.Plain("Initial world"), controller.headline().value, "the first undo takes back the format only")
        keys { primary(Key.Z) }
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "the next undo takes back the typing")
        assertEquals("s1:headline", controller.inlineEditingNodeId, "undo inside the session keeps editing")

        keys { primary(Key.Z, shift = true) }
        assertEquals(RichTextValue.Plain("Initial world"), controller.headline().value)
        keys { primary(Key.Z, shift = true) }
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Initial "), TextRun(text = "world", italic = true))), controller.headline().value)
    }

    @Test
    fun aToggleAtACollapsedCaretStylesTheTextTypedNext() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { primary(Key.U) }
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value, "a toggle at the caret changes nothing yet")

        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Initial"), TextRun(text = "!", underline = true))), controller.headline().value)

        onNodeWithTag(FIELD).performTextInput("?")
        waitForIdle()
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Initial"), TextRun(text = "!?", underline = true))),
            controller.headline().value,
            "typing on continues the underlined run",
        )
    }

    @Test
    fun boldOnEveryCharacterFormatsTheWholeBlockAndATogglesBackToPlain() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { primary(Key.A) }
        keys { primary(Key.B) }
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial"), weight = 700), controller.headline())

        keys { primary(Key.B) }
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial")), controller.headline(), "a second toggle removes it again")
    }

    @Test
    fun boldAlsoReplacesTheWeightAxisThatTheWeightSliderSet() = runComposeUiTest {
        val controller = controller(axes = mapOf("wght" to 300.0))
        openEditor(controller)
        keys { selectBack(3) }
        keys { primary(Key.B) }
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700, axes = mapOf("wght" to 700.0)))),
            controller.headline().value,
        )

        keys { primary(Key.B) }
        assertEquals(TextPayload(value = RichTextValue.Plain("Initial"), axes = mapOf("wght" to 300.0)), controller.headline())
    }

    @Test
    fun formattedTextSurvivesASaveAndLoadOfTheDeckFile() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        keys { selectBack(3) }
        keys { primary(Key.B) }
        keys { primary(Key.U) }
        keys { pressKey(Key.Escape) }

        val printed = CanonicalJson.print(controller.store.document)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed), printed)
        assertEquals(controller.store.document, decoded.document)
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700, underline = true))),
            decoded.document.slides.single().nodes.single().text!!.value,
        )
    }

    @Test
    fun onALaterBuildStepWithAllBuildsTheFormatAppliesToEveryStep() = runComposeUiTest {
        val controller = controller(beats = 2, beat = 1)
        assertTrue(controller.editAllBuilds)
        openEditor(controller)
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        keys { selectBack(1) }
        keys { primary(Key.B) }
        keys { pressKey(Key.Escape) }

        val expected = RichTextValue.Runs(listOf(TextRun(text = "Initial"), TextRun(text = "!", weight = 700)))
        assertEquals(expected, controller.headline(beat = 0).value, "All builds: the first step has the format too")
        assertEquals(expected, controller.headline(beat = 1).value)
    }

    @Test
    fun onALaterBuildStepWithThisBuildOnlyTheFormatStaysOnThatStep() = runComposeUiTest {
        val controller = controller(beats = 2, beat = 1)
        openEditor(controller)
        runOnIdle { controller.editAllBuilds = false } // `This build`, chosen in the inspector for the selected node.
        keys { selectBack(3) }
        keys { primary(Key.B) }
        keys { pressKey(Key.Escape) }

        assertEquals(RichTextValue.Plain("Initial"), controller.headline(beat = 0).value)
        assertEquals(RichTextValue.Runs(listOf(TextRun(text = "Init"), TextRun(text = "ial", weight = 700))), controller.headline(beat = 1).value)
    }

    @Test
    fun textTypedAfterDeletingAFormattedWordLooksTheSameBeforeAndAfterEsc() = runComposeUiTest {
        val controller = controller(value = RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))))
        openEditor(controller)
        keys { selectBack(5) }
        keys { pressKey(Key.Backspace) }
        onNodeWithTag(FIELD).performTextInput("there")
        waitForIdle()

        val expected = RichTextValue.Runs(listOf(TextRun(text = "Hello there")))
        assertEquals(expected, controller.headline().value, "the stage shows the style that is saved")
        keys { pressKey(Key.Escape) }
        assertNull(controller.inlineEditingNodeId)
        assertEquals(expected, controller.headline().value)
    }

    @Test
    fun aForwardDeleteAfterTypingAtAFormatChangeKeepsTheTypedStyle() {
        // "Hello " + bold "world": type "X" before "world", then forward delete the "w".
        val controller = controller(value = RichTextValue.Runs(listOf(TextRun(text = "Hello "), TextRun(text = "world", weight = 700))))
        assertTrue(controller.startInlineTextEdit("s1:headline"))
        assertTrue(controller.previewInlineTextEdits(listOf(TextRangeEdit(6, 0, "X"), TextRangeEdit(7, 1, "")), "Hello Xorld"))
        assertEquals(
            RichTextValue.Runs(listOf(TextRun(text = "Hello X"), TextRun(text = "orld", weight = 700))),
            controller.headline().value,
        )
    }

    @Test
    fun aReloadBeforeAnythingIsTypedIsNotOverwrittenByTheNextKey() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        runOnIdle {
            val doc = controller.store.document
            val slide = doc.slides.single()
            val changed = slide.nodes.single().copy(text = TextPayload(value = RichTextValue.Plain("Changed outside")))
            assertNotNull(controller.store.applyExternalChangeIfClean(doc.copy(slides = listOf(slide.copy(nodes = listOf(changed))))))
        }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "the editor stays open")
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        keys { pressKey(Key.Escape) }

        assertEquals(RichTextValue.Plain("Changed outside!"), controller.headline().value)
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(RichTextValue.Plain("Changed outside"), controller.headline().value, "undo takes back only the typing")
    }

    private fun DeckDocument.withoutHeadline() = copy(slides = slides.map { it.copy(nodes = emptyList()) })

    private fun ComposeUiTest.assertEditorClosedWithNothingWritten(controller: DocumentElementInspectorController, expected: DeckDocument) {
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "the editor closes")
        assertTrue(controller.selectedNodeIds.isEmpty(), "the deleted element is not selected any more")
        assertEquals(expected, controller.store.document)
        assertFalse(controller.store.hasOpenTransaction)
        onNodeWithTag("test-stage-root").assertIsFocused()
        // The outside change itself is the only undo step.
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals(RichTextValue.Plain("Initial"), controller.headline().value)
        assertFalse(controller.store.canUndo)
    }

    @Test
    fun anOutsideChangeThatDeletesTheElementClosesTheEditor() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        val changed = controller.store.document.withoutHeadline()
        runOnIdle { assertNotNull(controller.store.applyExternalChangeIfClean(changed)) }
        assertEditorClosedWithNothingWritten(controller, changed)
    }

    @Test
    fun anOutsideChangeThatDeletesTheSlideClosesTheEditor() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        val changed = controller.store.document.copy(slides = listOf(SlideSpec(id = "s2", beats = listOf(BeatSpec()))))
        runOnIdle { assertNotNull(controller.store.applyExternalChangeIfClean(changed)) }
        assertEditorClosedWithNothingWritten(controller, changed)
    }

    @Test
    fun aForcedReloadThatDeletesTheElementClosesTheEditorWithTypedText() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        val changed = controller.store.document.withoutHeadline()
        runOnIdle { controller.store.applyExternalChange(changed) }
        assertEditorClosedWithNothingWritten(controller, changed)
    }

    @Test
    fun typedTextIsKeptAsAConflictWhenTheFileDeletesTheElement() = runComposeUiTest {
        val controller = controller()
        openEditor(controller)
        onNodeWithTag(FIELD).performTextInput("!")
        waitForIdle()
        val conflict = ConflictInfo(ConflictKind.Unwritten, targetPath = "deck", theirsPath = "deck", theirsHash = "hash", reason = "changed")
        runOnIdle { assertNull(controller.store.applyExternalChangeIfClean(controller.store.document.withoutHeadline(), conflictOnDirty = conflict)) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "the element is still there, so the editor stays open")
        keys { pressKey(Key.Escape) }
        assertEquals(RichTextValue.Plain("Initial!"), controller.headline().value)
        assertIs<SyncState.Conflict>(controller.store.sync)
    }

    private companion object {
        const val FIELD = "ciacola-doc-inline-text-field"
    }
}
