package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.DeleteSurroundingTextCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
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
import dev.sebastiano.ciacola.document.TextRangeEdit
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.datatransfer.StringSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Edits in repeated text (`aaaa`, `日日日`, `abab`) in the in-place editor (#162). The same text at
 * two places makes a diff of the two strings guess the wrong place, so marks, formats and manual
 * delays would follow the wrong characters. Each edit must land where it happened, however it is
 * made: typing, an input method composition, a paste, Backspace or an input method deletion.
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class InPlaceRepeatedTextEditTest {

    /** [text] with a mark on each character, the second character bold, and a manual delay on each character. */
    private fun document(text: String, marks: List<IntRange> = text.indices.map { it..it }): DeckDocument {
        val runs = listOf(TextRun(text.substring(0, 1)), TextRun(text.substring(1, 2), weight = 700), TextRun(text.substring(2))).filter { it.text.isNotEmpty() }
        val occurrences = HashMap<Char, Int>()
        val delays = text.mapIndexed { i, c -> "$c#${occurrences.merge(c, 1, Int::plus)!! - 1}" to 100 + 10 * i }.toMap()
        return DeckDocument(
            id = "repeated-text",
            title = "Repeated text",
            themes = mapOf("dark" to DeckThemeSpec()),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = HEADLINE,
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 900.0, h = 80.0),
                            text = TextPayload(
                                value = RichTextValue.Runs(runs),
                                morph = TextMorphSpec(by = MorphBy.Character, stagger = Stagger(manual = delays)),
                            ),
                        ),
                    ) + marks.mapIndexed { i, r -> NodeSpec(id = "s1:mark$i", mark = MarkPayload(anchor = HEADLINE, start = r.first, end = r.last + 1)) },
                ),
            ),
        )
    }

    private class Editor(val test: ComposeUiTest, val inputMethod: () -> PlatformTextInputMethodRequest, val clipboard: (String) -> Unit) {
        fun select(start: Int, end: Int = start) = with(test) {
            onNodeWithTag(FIELD).performTextInputSelection(TextRange(start, end))
            waitForIdle()
        }

        /**
         * Pastes [text] over the selection. The field pastes in a coroutine of its own, and `waitForIdle`
         * does not wait for a queued coroutine, so without this wait the paste can land after the
         * session ended (or never) and the deck keeps the text it had.
         */
        fun paste(text: String) = with(test) {
            clipboard(text)
            val field = onNodeWithTag(FIELD)
            fun shown() = field.fetchSemanticsNode().config.let { it[SemanticsProperties.EditableText].text to it[SemanticsProperties.TextSelectionRange] }
            val (before, selection) = shown()
            val pasted = before.replaceRange(selection.min, selection.max, text) to TextRange(selection.min + text.length)
            field.performSemanticsAction(SemanticsActions.PasteText)
            waitUntil(conditionDescription = "the field shows the paste", timeoutMillis = 10_000) { shown() == pasted }
            waitForIdle()
        }

        fun send(vararg commands: androidx.compose.ui.text.input.EditCommand) = with(test) {
            for (command in commands) {
                runOnIdle { inputMethod().onEditCommand(listOf(command)) }
                waitForIdle()
            }
        }
    }

    /**
     * The deck after an in-place session on [doc] that runs [act] and then leaves with Escape. [act] must
     * turn the text into [text]: the session ends only once both the field and the deck show it.
     */
    private fun edited(doc: DeckDocument, text: String, act: Editor.() -> Unit): DeckDocument {
        var result: DeckDocument? = null
        runComposeUiTest {
            val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
            val requests = mutableListOf<PlatformTextInputMethodRequest>()
            var clip = ""
            val clipboard = object : Clipboard {
                override suspend fun getClipEntry(): ClipEntry = ClipEntry(StringSelection(clip))
                override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
                override val nativeClipboard: Any get() = this
            }
            val stageFocus = FocusRequester()
            setKeymapContent {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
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
            waitUntil { requests.isNotEmpty() }
            Editor(this, { requests.last() }, { clip = it }).act()
            // The field showing the edit does not prove that the session recorded it: Escape could save the
            // session before the edit reached it. Wait until the deck's live preview shows the edited text too.
            // An edit that never reaches the deck then fails here, by name, and not as a moved mark.
            val field = onNodeWithTag(FIELD)
            fun fieldText() = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
            waitUntil(conditionDescription = "the field and the deck show \"$text\"", timeoutMillis = 10_000) {
                fieldText() == text && controller.store.document.headline() == text
            }
            field.performKeyInput { pressKey(Key.Escape) }
            waitUntil(conditionDescription = "Escape ends the session", timeoutMillis = 10_000) { controller.inlineEditingNodeId == null }
            waitForIdle()
            result = controller.store.document
        }
        return checkNotNull(result)
    }

    /** The deck that the normal save path gives for [edit] on [doc], told exactly where the edit is. */
    private fun expected(doc: DeckDocument, edit: TextRangeEdit): DeckDocument {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
        assertTrue(controller.startInlineTextEdit(HEADLINE))
        controller.previewInlineTextEdits(listOf(edit), edit.applyTo(doc.headline()))
        controller.saveInlineTextEdit()
        return controller.store.document
    }

    private fun DeckDocument.headline(): String = slides.first().nodes.first { it.id == HEADLINE }.text!!.value.plainText

    /** The headline with its runs, manual delays and marks, so a failure shows where each one went. */
    private fun DeckDocument.describe(): String {
        val text = slides.first().nodes.first { it.id == HEADLINE }.text!!
        val runs = (text.value as? RichTextValue.Runs)?.runs?.joinToString { "\"${it.text}\"${it.weight?.let { w -> "@$w" }.orEmpty()}" }
        return "\"${headline()}\" runs=[$runs] delays=${text.morph?.stagger?.manual} marks=${marks().map { "[${it.start}, ${it.end})" }}"
    }

    private fun DeckDocument.marks(): List<MarkPayload> = slides.first().nodes.mapNotNull { it.mark }

    @Test
    fun aCompositionCommittedAtTheStartOfRepeatedTextMovesTheMarkAfterIt() {
        val doc = document("日日", marks = listOf(1..1))
        val saved = edited(doc, "日日日") {
            select(0)
            send(SetComposingTextCommand("に", 1), CommitTextCommand("日", 1))
        }
        assertEquals("日日日", saved.headline())
        assertEquals(listOf(MarkPayload(anchor = HEADLINE, start = 2, end = 3)), saved.marks(), "the mark stays on its own character")
    }

    @Test
    fun aPasteNextToTheSameCharacterKeepsTheMarksOnTheirOwnCharacters() {
        // The case that once failed in a full gate: the paste had not landed when Escape ended the session.
        val doc = document("abab")
        val saved = edited(doc, "abbab") { select(1); paste("b") }
        assertEquals("abbab", saved.headline())
        assertEquals(expected(doc, TextRangeEdit(1, 0, "b")), saved)
    }

    @Test
    fun everyEditInRepeatedTextKeepsMarksFormatsAndDelaysOnTheirCharacters() {
        val failures = mutableListOf<String>()
        for (text in listOf("aaaa", "日日日", "abab")) {
            val doc = document(text)
            fun check(name: String, edit: TextRangeEdit, act: Editor.() -> Unit) {
                val actual = edited(doc, edit.applyTo(text), act)
                val want = expected(doc, edit)
                if (actual != want) failures += "$name on \"$text\": $edit\n  got:  ${actual.describe()}\n  want: ${want.describe()}"
            }
            for (at in 0..text.length) {
                val c = text[minOf(at, text.length - 1)].toString()
                val insert = TextRangeEdit(at, 0, c)
                check("typing", insert) { select(at); test.onNodeWithTag(FIELD).performTextInput(c); test.waitForIdle() }
                check("composition", insert) { select(at); send(SetComposingTextCommand(c, 1), CommitTextCommand(c, 1)) }
                check("paste", insert) { select(at); paste(c) }
            }
            for (at in text.indices) {
                // The replacement is the next character, so the text around it repeats as much as it can.
                val r = text[(at + 1) % text.length].toString()
                val replace = TextRangeEdit(at, 1, r)
                check("typing over a selection", replace) { select(at, at + 1); test.onNodeWithTag(FIELD).performTextInput(r); test.waitForIdle() }
                check("composition over a selection", replace) { select(at, at + 1); send(SetComposingTextCommand(r, 1), CommitTextCommand(r, 1)) }
                check("paste over a selection", replace) { select(at, at + 1); paste(r) }
                val delete = TextRangeEdit(at, 1, "")
                check("Backspace", delete) { select(at + 1); test.onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Backspace) }; test.waitForIdle() }
                check("input method deletion", delete) { select(at + 1); send(DeleteSurroundingTextCommand(1, 0)) }
            }
        }
        assertEquals(emptyList(), failures, "edits that moved a mark, a format or a delay off its characters")
    }

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
    }
}
