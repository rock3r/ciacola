package dev.sebastiano.ciacola.inspector.element

import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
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
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.shortcut
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * In-place text editing on the stage (#162, phase 1): the session's keys, how it ends, and how it
 * lands in the document. Enter types a new line; Esc leaves editing and keeps the change; each action
 * stays its own undo step after the session, as in Keynote; read-only decks never edit.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class, ExperimentalJewelApi::class)
class InPlaceTextEditorTest {

    private fun document(markOverWorld: Boolean = false) = DeckDocument(
        id = "in-place-text",
        title = "In-place text",
        themes = mapOf("dark" to DeckThemeSpec()),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOfNotNull(
                    NodeSpec(
                        id = "s1:headline",
                        frame = FrameSpec(x = 120.0, y = 120.0, w = 420.0, h = 80.0),
                        text = TextPayload(value = RichTextValue.Plain("Initial")),
                    ),
                    NodeSpec(
                        id = "s1:shape",
                        frame = FrameSpec(x = 120.0, y = 600.0, w = 200.0, h = 80.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                    ),
                    if (markOverWorld) {
                        NodeSpec(id = "s1:mark", mark = MarkPayload(anchor = "s1:headline", start = 8, end = 13))
                    } else {
                        null
                    },
                ),
            ),
        ),
    )

    private fun controller(
        doc: DeckDocument = document(),
        sync: SyncState? = null,
    ): DocumentElementInspectorController {
        val store = if (sync == null) {
            DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        } else {
            DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded, initialSync = sync)
        }
        return DocumentElementInspectorController(store).apply { selectLocation("s1", 0) }
    }

    private fun DocumentElementInspectorController.headline(): String? =
        store.document.slides.first().nodes.first { it.id == "s1:headline" }.text?.value?.plainText

    /** Studio's stage: a focusable box under the overlay, which binds the stage keys itself. */
    private fun ComposeUiTest.mountStage(
        controller: DocumentElementInspectorController,
        enabled: () -> Boolean = { true },
        blocked: () -> Boolean = { false },
        onRestore: () -> Unit = {},
        inputMethod: PlatformTextInputInterceptor = PlatformTextInputInterceptor { request, next -> next.startInputMethod(request) },
    ) {
        val stageFocus = FocusRequester()
        setKeymapContent {
            InterceptPlatformTextInput(inputMethod) {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    DocumentStageDirectEditOverlay(
                        controller = controller,
                        stageScale = 0.5f,
                        enabled = enabled(),
                        inlineEditBlockedProvider = blocked,
                        onRestoreStageFocus = {
                            onRestore()
                            runCatching { stageFocus.requestFocus() }
                        },
                    ) {
                        Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag("test-stage-root"))
                    }
                }
            }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("s1:headline") }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        waitForIdle()
    }

    private fun ComposeUiTest.openWithEnter(controller: DocumentElementInspectorController) {
        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "Enter on a selected text node edits it in place")
        onNodeWithTag("ciacola-doc-inline-text-field").assertIsFocused()
    }

    private val field get() = "ciacola-doc-inline-text-field"

    @Test
    fun escLeavesEditingKeepsTheChangeAndTheNextEscClearsTheSelection() = runComposeUiTest {
        val controller = controller()
        var restores = 0
        mountStage(controller, onRestore = { restores++ })
        openWithEnter(controller)

        onNodeWithTag(field).performTextInput(" A")
        waitForIdle()
        onNodeWithTag(field).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        assertNull(controller.inlineEditingNodeId, "Esc leaves editing")
        assertEquals("Initial A", controller.headline(), "Esc keeps the change, as in Keynote")
        assertEquals(setOf("s1:headline"), controller.selectedNodeIds, "the edited node stays selected")
        assertTrue(restores >= 1, "the stage takes the keyboard back")
        onNodeWithTag("test-stage-root").assertIsFocused()

        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertTrue(controller.selectedNodeIds.isEmpty(), "the next Esc clears the selection")
    }

    @Test
    fun eachActionStaysItsOwnUndoStepAfterTheSessionAndUndoInsideStepsTheSessionHistory() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)
        openWithEnter(controller)

        onNodeWithTag(field).performTextInput(" one")
        waitForIdle()
        onNodeWithTag(field).performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag(field).performTextInput("two")
        waitForIdle()
        assertEquals("Initial one\ntwo", controller.headline(), "the stage shows each keystroke")
        assertTrue(controller.store.hasOpenTransaction, "nothing reaches the history while typing")

        // ⌘Z / Ctrl+Z inside the session steps the session's own text history, not the document's.
        onNodeWithTag(field).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId, "undo inside the session keeps editing")
        assertEquals("Initial one\n", controller.headline(), "the session's last change is undone")

        onNodeWithTag(field).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        assertEquals("Initial one\n", controller.headline())

        // After the session, each document undo takes back one action: the new line, then the typing.
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals("Initial one", controller.headline(), "the first undo takes back the new line")
        runOnIdle { controller.performUndo() }
        waitForIdle()
        assertEquals("Initial", controller.headline(), "the next undo takes back the typing")
        assertFalse(controller.store.canUndo, "the session made exactly two undo steps")
    }

    @Test
    fun undoInsideTheSessionStepsBackOverANewLineAndTheTextTypedBeforeIt() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)
        openWithEnter(controller)

        onNodeWithTag(field).performTextInput(" one")
        waitForIdle()
        onNodeWithTag(field).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Initial one\n", controller.headline())

        onNodeWithTag(field).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Initial one", controller.headline(), "the first undo takes back the new line")

        onNodeWithTag(field).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) } }
        waitForIdle()
        assertEquals("Initial", controller.headline(), "the next undo takes back the text typed before Enter")
        assertEquals("s1:headline", controller.inlineEditingNodeId, "undo inside the session keeps editing")
    }

    @Test
    fun aClickOutsideTheTextEndsTheSessionAndKeepsTheText() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)
        openWithEnter(controller)
        onNodeWithTag(field).performTextInput("!")
        waitForIdle()

        // Empty stage, far from the headline: the click ends the session, then clears the selection.
        onNodeWithTag("test-stage-root").performMouseInput { click(Offset(900f, 500f)) }
        waitForIdle()

        assertNull(controller.inlineEditingNodeId)
        assertEquals("Initial!", controller.headline())
        assertFalse(controller.store.hasOpenTransaction)
        assertTrue(controller.store.canUndo)
    }

    @Test
    fun readOnlyDecksNeverStartAnEditAndSayWhyOnTheText() = runComposeUiTest {
        val controller = controller(sync = SyncState.ReadOnly("Read-only fixture"))
        mountStage(controller)
        val notice = "ciacola-stage-read-only-notice"
        onNodeWithTag(notice).assertDoesNotExist()

        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "Enter does not edit a read-only deck")
        onNodeWithTag(notice).assertIsDisplayed()
        onNodeWithText(READ_ONLY_TEXT_NOTICE).assertIsDisplayed()

        // The notice stays until the selection changes: Esc clears the selection, and the notice with it.
        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag(notice).assertDoesNotExist()

        // A double-click on the headline (stage 120,120 at a 0.5 zoom) does not edit either, and says why.
        onNodeWithTag("test-stage-root").performMouseInput { doubleClick(Offset(80f, 70f)) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "a double-click does not edit a read-only deck")
        assertEquals(setOf("s1:headline"), controller.selectedNodeIds)
        onNodeWithTag(notice).assertIsDisplayed()
        assertFalse(controller.startInlineTextEdit("s1:headline"))
        onNodeWithTag("ciacola-doc-inline-text-editor").assertDoesNotExist()

        // Its own close button dismisses it, and the selection stays.
        onNodeWithContentDescription(READ_ONLY_NOTICE_DISMISS).performClick()
        waitForIdle()
        onNodeWithTag(notice).assertDoesNotExist()
        assertEquals(setOf("s1:headline"), controller.selectedNodeIds)
    }

    @Test
    fun aWritableDeckNeverShowsTheReadOnlyNotice() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)
        openWithEnter(controller)
        onNodeWithTag("ciacola-stage-read-only-notice").assertDoesNotExist()
    }

    /** Mounts the stage with an input method that tests drive through the field's own request. */
    private fun ComposeUiTest.mountWithInputMethod(controller: DocumentElementInspectorController): () -> PlatformTextInputMethodRequest {
        val requests = mutableListOf<PlatformTextInputMethodRequest>()
        mountStage(controller, inputMethod = PlatformTextInputInterceptor { request, next ->
            requests += request
            next.startInputMethod(request)
        })
        openWithEnter(controller)
        waitUntil { requests.isNotEmpty() }
        return { requests.last() }
    }

    @Test
    fun aCompositionShowsOnTheStageAndEndingTheSessionDuringItDropsIt() = runComposeUiTest {
        val controller = controller()
        val inputMethod = mountWithInputMethod(controller)

        runOnIdle { inputMethod().onEditCommand(listOf(SetComposingTextCommand("にほ", 1))) }
        waitForIdle()
        assertEquals("Initialにほ", controller.headline(), "the stage shows the text being composed")

        onNodeWithTag(field).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        assertEquals("Initial", controller.headline(), "half-typed text never reaches the deck")
        assertFalse(controller.store.canUndo, "a dropped composition leaves nothing to undo")
    }

    @Test
    fun committedInputMethodTextIsKeptAndMovesAMarkAfterIt() = runComposeUiTest {
        val doc = document(markOverWorld = true).let { d ->
            d.copy(
                slides = d.slides.map { s ->
                    s.copy(nodes = s.nodes.map { n -> if (n.id == "s1:headline") n.copy(text = TextPayload(value = RichTextValue.Plain("Initial world"))) else n })
                },
            )
        }
        val controller = controller(doc)
        val inputMethod = mountWithInputMethod(controller)
        // The caret is at the end: put it before "world", where the composition starts.
        onNodeWithTag(field).performTextInputSelection(TextRange(8))
        waitForIdle()

        runOnIdle { inputMethod().onEditCommand(listOf(SetComposingTextCommand("にほ", 1))) }
        waitForIdle()
        runOnIdle { inputMethod().onEditCommand(listOf(CommitTextCommand("日本", 1))) }
        waitForIdle()
        onNodeWithTag(field).performKeyInput { pressKey(Key.Escape) }
        waitForIdle()

        assertEquals("Initial 日本world", controller.headline())
        val mark = controller.store.document.slides.first().nodes.first { it.id == "s1:mark" }.mark
        assertEquals(10, mark?.start, "the mark still starts at \"world\"")
        assertEquals(15, mark?.end, "the mark still ends after \"world\"")
    }

    @Test
    fun marksOverTheEditedTextAreRemappedWhenTheSessionEnds() {
        val doc = document(markOverWorld = true).let { d ->
            d.copy(
                slides = d.slides.map { s ->
                    s.copy(nodes = s.nodes.map { n -> if (n.id == "s1:headline") n.copy(text = TextPayload(value = RichTextValue.Plain("Initial world"))) else n })
                },
            )
        }
        val controller = controller(doc)
        assertTrue(controller.startInlineTextEdit("s1:headline"))
        // Typed in two keystrokes at the start: "Oh, " moves "world" four characters right.
        controller.previewInlineTextEdits(listOf(TextRangeEdit(0, 0, "Oh")), "OhInitial world")
        controller.previewInlineTextEdits(listOf(TextRangeEdit(0, 0, "Oh"), TextRangeEdit(2, 0, ", ")), "Oh, Initial world")
        controller.saveInlineTextEdit()

        val mark = controller.store.document.slides.first().nodes.first { it.id == "s1:mark" }.mark
        assertEquals("Oh, Initial world", controller.headline())
        assertEquals(12, mark?.start, "the mark still starts at \"world\"")
        assertEquals(17, mark?.end, "the mark still ends after \"world\"")
        controller.store.undo()
        val undone = controller.store.document.slides.first().nodes.first { it.id == "s1:mark" }.mark
        assertEquals(8, undone?.start, "undo puts the mark back with the text")
        assertEquals(13, undone?.end)
    }

    @Test
    fun aHeldEnterThatOpenedTheEditorNeverTypesOrClosesIt() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)
        onNodeWithTag("test-stage-root").performKeyInput { keyDown(Key.Enter) }
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
        onNodeWithTag(field).assertIsFocused()

        // OS auto-repeat of the same press, quick and slow.
        repeat(12) { i ->
            mainClock.advanceTimeBy(if (i == 0) 600 else 90)
            onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
            waitForIdle()
            assertEquals("s1:headline", controller.inlineEditingNodeId, "a held Enter never ends the session")
        }
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyUp))
        waitForIdle()
        onNodeWithTag(field).assertTextEquals("Initial")
        assertEquals("Initial", controller.headline(), "the opening press typed nothing")
    }

    @Test
    fun primaryEnterSavesAndANonTextNodeNeverOpens() = runComposeUiTest {
        val controller = controller()
        mountStage(controller)

        runOnIdle { controller.selectNode("s1:shape") }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        onNodeWithTag("test-stage-root").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId, "Enter on a shape does not edit")

        runOnIdle { controller.selectNode("s1:headline") }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        openWithEnter(controller)
        onNodeWithTag(field).performTextInput(" B")
        onNodeWithTag(field).performKeyInput { withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) } }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        assertEquals("Initial B", controller.headline())
        onNodeWithTag("test-stage-root").assertIsFocused()
    }

    @Test
    fun spaceTypesAndNeverReachesTheStage() = runComposeUiTest {
        val controller = controller()
        var leakedSpaces = 0
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp).shortcut(StudioActions.PlayPause) { leakedSpaces++ }) {
                    DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f)
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.startInlineTextEdit("s1:headline") }
        waitForIdle()
        onNodeWithTag(field).performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(0, leakedSpaces, "Space in the editor never plays the timeline")
    }

    @Test
    fun disablingTheOverlayOrBlockingEditsSavesTheSessionWithoutStealingFocus() = runComposeUiTest {
        val controller = controller()
        var overlayEnabled by mutableStateOf(true)
        var editBlocked by mutableStateOf(false)
        var restores = 0
        mountStage(controller, enabled = { overlayEnabled }, blocked = { editBlocked }, onRestore = { restores++ })

        openWithEnter(controller)
        onNodeWithTag(field).performTextInput(" Draft")
        waitForIdle()
        val before = restores
        runOnIdle { overlayEnabled = false }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        onNodeWithTag("ciacola-doc-inline-text-editor").assertDoesNotExist()
        assertEquals(before, restores, "Review or Present does not pull the keyboard back to the stage")
        assertEquals("Initial Draft", controller.headline())

        runOnIdle { overlayEnabled = true }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        openWithEnter(controller)
        runOnIdle { editBlocked = true }
        waitForIdle()
        assertNull(controller.inlineEditingNodeId)
        onNodeWithTag("ciacola-doc-inline-text-editor").assertDoesNotExist()
    }

    @Test
    fun windowBlurKeepsTheSessionAndClearsTheEnterGuard() = runComposeUiTest {
        val controller = controller()
        var windowFocused by mutableStateOf(true)
        val stageFocus = FocusRequester()
        setKeymapContent {
            CompositionLocalProvider(
                LocalWindowInfo provides object : WindowInfo {
                    override val isWindowFocused: Boolean get() = windowFocused
                },
            ) {
                CiacolaJewelTheme(isDark = true) {
                    Box(
                        Modifier
                            .size(960.dp, 540.dp)
                            .focusRequester(stageFocus)
                            .focusable()
                            .onKeyEvent { ev -> DocumentElementInspectorKeys.handleKeyEvent(controller, ev, allowInlineEnter = true) }
                            .testTag("test-stage-root"),
                    ) {
                        DocumentStageDirectEditOverlay(
                            controller = controller,
                            stageScale = 0.5f,
                            onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } },
                        )
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode("s1:headline") }
        waitForIdle()
        onNodeWithTag("test-stage-root").requestFocus()
        waitForIdle()

        // An orphaned key-down (no key-up) leaves the Enter guard armed while the window has focus.
        onRoot().performKeyPress(KeyEvent(Key.Enter, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals("s1:headline", controller.inlineEditingNodeId)
        assertTrue(controller.swallowNextEnterKeyUp)

        windowFocused = false
        waitForIdle()
        assertFalse(controller.swallowNextEnterKeyUp, "a window blur clears the guard")
        assertEquals("s1:headline", controller.inlineEditingNodeId, "switching apps keeps the session open")
    }

    @Test
    fun overlayDisposeClearsTheEnterGuard() = runComposeUiTest {
        val controller = controller()
        var showOverlay by mutableStateOf(true)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    if (showOverlay) DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f)
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.swallowNextEnterKeyUp = true }
        waitForIdle()
        showOverlay = false
        waitForIdle()
        assertFalse(controller.swallowNextEnterKeyUp, "the overlay's dispose clears the guard")
    }
}
