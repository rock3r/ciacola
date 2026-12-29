package dev.sebastiano.ciacola.inspector.element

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
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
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
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How an input method composition ends in the in-place editor (#162). However the session ends or
 * goes on, the saved deck and its undo history must be those of a session in which the composition
 * never began. Committed text must count as text typed directly, also while more is composed after it.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class InPlaceCompositionExitTest {

    private fun document() = DeckDocument(
        id = "composition-exit",
        title = "Composition exit",
        themes = mapOf("dark" to DeckThemeSpec()),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = HEADLINE, frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 80.0), text = TextPayload(value = RichTextValue.Plain("Initial world"))),
                    // A mark over "world", which every edit before it must move.
                    NodeSpec(id = "s1:mark", mark = MarkPayload(anchor = HEADLINE, start = 8, end = 13)),
                ),
            ),
            SlideSpec(id = "s2", beats = listOf(BeatSpec()), nodes = emptyList()),
        ),
    )

    /** What a session left: the saved deck, then each deck that one more undo gives. */
    private data class Outcome(val saved: DeckDocument, val history: List<DeckDocument>)

    /** One run of the editor. [act] runs with the editor open and must end the session. */
    private fun run(act: ComposeUiTest.(Editor) -> Unit): Outcome {
        var outcome: Outcome? = null
        runComposeUiTest {
            val controller = DocumentElementInspectorController(DeckDocumentStore(document(), initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
            val requests = mutableListOf<PlatformTextInputMethodRequest>()
            var windowFocused by mutableStateOf(true)
            val stageFocus = FocusRequester()
            setKeymapContent {
                CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo {
                    override val isWindowFocused: Boolean get() = windowFocused
                }) {
                    InterceptPlatformTextInput(PlatformTextInputInterceptor { request, next -> requests += request; next.startInputMethod(request) }) {
                        CiacolaJewelTheme(isDark = true) {
                            Box(Modifier.size(960.dp, 540.dp)) {
                                DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f, onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }) {
                                    Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                                }
                            }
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
            assertEquals(HEADLINE, controller.inlineEditingNodeId)
            waitUntil { requests.isNotEmpty() }
            // Typing before anything else, so the history has a step the composition must not join.
            onNodeWithTag(FIELD).performTextInputSelection(TextRange(0))
            onNodeWithTag(FIELD).performTextInput("Ah ")
            waitForIdle()

            act(Editor(this, controller, { requests.last() }, { windowFocused = it }))
            assertNull(controller.inlineEditingNodeId, "the session ended")

            val saved = controller.store.document
            val history = buildList {
                while (controller.store.canUndo) {
                    runOnIdle { controller.performUndo() }
                    waitForIdle()
                    add(controller.store.document)
                }
            }
            outcome = Outcome(saved, history)
        }
        return checkNotNull(outcome)
    }

    private class Editor(
        val test: ComposeUiTest,
        val controller: DocumentElementInspectorController,
        val inputMethod: () -> PlatformTextInputMethodRequest,
        val setWindowFocused: (Boolean) -> Unit,
    ) {
        fun select(start: Int, end: Int = start) = with(test) {
            onNodeWithTag(FIELD).performTextInputSelection(TextRange(start, end))
            waitForIdle()
        }

        fun compose(text: String) = with(test) {
            runOnIdle { inputMethod().onEditCommand(listOf(SetComposingTextCommand(text, 1))) }
            waitForIdle()
        }

        fun commit(text: String) = with(test) {
            runOnIdle { inputMethod().onEditCommand(listOf(CommitTextCommand(text, 1))) }
            waitForIdle()
        }

        /** One step of a Korean input method: [committed] is final, and [composing] begins after it. */
        fun commitAndCompose(committed: String, composing: String) = with(test) {
            runOnIdle { inputMethod().onEditCommand(listOf(CommitTextCommand(committed, 1), SetComposingTextCommand(composing, 1))) }
            waitForIdle()
        }

        fun escape() = with(test) {
            onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
            waitForIdle()
        }
    }

    /**
     * One way a session meets a composition: [before] sets it up, and [end] ends the session.
     * The composition, if any, happens between the two.
     */
    private class Exit(val name: String, val before: Editor.() -> Unit = {}, val end: Editor.() -> Unit)

    private val exits = listOf(
        Exit("Escape", end = { escape() }),
        Exit("a click outside the text", end = {
            with(test) {
                onNodeWithTag(STAGE).performMouseInput { click(Offset(940f, 520f)) }
                waitForIdle()
            }
        }),
        Exit("a slide change", end = {
            with(test) {
                runOnIdle { controller.selectLocation("s2", 0) }
                waitForIdle()
            }
        }),
        Exit("the window losing focus, then Escape", end = {
            setWindowFocused(false)
            test.waitForIdle()
            setWindowFocused(true)
            test.waitForIdle()
            escape()
        }),
        Exit("a toolbar action", before = { select(3, 10) }, end = {
            with(test) {
                onNodeWithTag("ciacola-text-toolbar-bold").performClick()
                waitForIdle()
            }
            escape()
        }),
        Exit("the highlight key, then Escape", before = { select(3, 10) }, end = {
            with(test) {
                onNodeWithTag(FIELD).performKeyInput {
                    withKeyDown(PrimaryModifierKey) { withKeyDown(Key.ShiftLeft) { withKeyDown(Key.AltLeft) { pressKey(Key.H) } } }
                }
                waitForIdle()
            }
            if (controller.inlineEditingNodeId != null) escape()
        }),
        Exit("Escape, over a selection that has a mark", before = { select(9, 17) }, end = { escape() }),
    )

    @Test
    fun everyWayOutOfAnOpenCompositionLeavesTheDeckAndHistoryAsIfItNeverBegan() {
        for (exit in exits) {
            val expected = run { editor -> editor.(exit.before)(); editor.(exit.end)() }
            val actual = run { editor ->
                editor.(exit.before)()
                editor.compose("にほ")
                editor.compose("にほん")
                editor.(exit.end)()
            }
            assertEquals(expected.saved, actual.saved, "${exit.name}: the saved deck")
            assertEquals(expected.history, actual.history, "${exit.name}: the undo history")
        }
    }

    @Test
    fun aCommittedCompositionCountsAsTextTypedDirectly() {
        val expected = run { editor ->
            editor.select(11)
            test(editor) { onNodeWithTag(FIELD).performTextInput("日本") }
            editor.escape()
        }
        val actual = run { editor ->
            editor.select(11)
            editor.compose("にほ")
            editor.compose("にほん")
            editor.commit("日本")
            editor.escape()
        }
        assertEquals(expected.saved, actual.saved)
        assertEquals(expected.history, actual.history, "the provisional kana never reach the history")
        assertEquals("Ah Initial 日本world", actual.saved.headline())
    }

    @Test
    fun committedSyllablesStayWhenTheSessionEndsWhileTheNextOneIsComposed() {
        for (exit in exits.filter { it.name in setOf("Escape", "a click outside the text", "a slide change") }) {
            val expected = run { editor ->
                editor.select(11)
                test(editor) { onNodeWithTag(FIELD).performTextInput("안녕") }
                editor.(exit.end)()
            }
            val actual = run { editor ->
                editor.select(11)
                editor.compose("안")
                editor.commitAndCompose("안", "녕")
                editor.commitAndCompose("녕", "하")
                editor.(exit.end)()
            }
            assertEquals("Ah Initial 안녕world", actual.saved.headline(), exit.name)
            assertEquals(expected.saved, actual.saved, "${exit.name}: the saved deck")
            assertEquals(expected.history, actual.history, "${exit.name}: the undo history")
        }
    }

    @Test
    fun committedSyllablesReplaceTheSelectionTheyWereTypedOver() {
        val outcome = run { editor ->
            editor.select(3, 10) // "Initial"
            editor.compose("안")
            editor.commitAndCompose("안", "녕")
            editor.escape()
        }
        assertEquals("Ah 안 world", outcome.saved.headline())
        assertEquals(MarkPayload(anchor = HEADLINE, start = 5, end = 10), outcome.saved.mark(), "the mark is still on \"world\"")
    }

    @Test
    fun aCompositionOverASelectionThatIsThrownAwayGivesTheSelectedTextBack() {
        val outcome = run { editor ->
            editor.select(3, 10) // "Initial"
            editor.compose("にほ")
            with(editor.test) { assertEquals("Ah にほ world", editor.controller.store.document.headline(), "the stage shows the composition") }
            editor.escape()
        }
        assertEquals("Ah Initial world", outcome.saved.headline(), "the text the composition replaced is back")
        assertEquals(MarkPayload(anchor = HEADLINE, start = 11, end = 16), outcome.saved.mark(), "the mark is still on \"world\"")
    }

    @Test
    fun aThrownAwayCompositionLeavesTheUndoHistory() {
        val outcome = run { editor ->
            editor.compose("にほ")
            editor.escape()
        }
        assertEquals(listOf("Initial world"), outcome.history.map { it.headline() }, "one undo takes back the typing, and nothing brings back the kana")
        assertTrue(outcome.history.none { "に" in it.headline() })
    }

    private inline fun test(editor: Editor, block: ComposeUiTest.() -> Unit) {
        editor.test.block()
        editor.test.waitForIdle()
    }

    private fun DeckDocument.headline(): String = slides.first().nodes.first { it.id == HEADLINE }.text!!.value.plainText

    private fun DeckDocument.mark(): MarkPayload? = slides.first().nodes.first { it.id == "s1:mark" }.mark

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
    }
}
