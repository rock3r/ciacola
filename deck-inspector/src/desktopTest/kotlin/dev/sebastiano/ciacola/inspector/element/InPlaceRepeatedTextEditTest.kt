package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
class InPlaceRepeatedTextEditTest {

    @Test
    fun aCompositionCommittedAtTheStartOfRepeatedTextMovesTheMarkAfterIt() = runComposeUiTest {
        val doc = document(text = "日日", marks = listOf(1..1))
        val host = mountHost()

        val saved = host.runEdit(doc, expectedText = "日日日") {
            select(0)
            compose("に")
            commit("日")
        }

        assertEquals("日日日", saved.headlineText())
        assertEquals(
            MarkPayload(anchor = HEADLINE, start = 2, end = 3),
            saved.slides.first().nodes.first { it.id == "s1:mark-0" }.mark,
        )
    }

    @Test
    fun aPasteNextToTheSameCharacterKeepsTheMarksOnTheirOwnCharacters() = runComposeUiTest {
        val doc = document(text = "abab")
        val host = mountHost()

        val saved = host.runEdit(doc, expectedText = "abbab") {
            select(1)
            paste("b")
        }

        assertEquals("abbab", saved.headlineText())
        assertEquals(reference(doc, TextRangeEdit(1, 0, "b")), saved)
    }

    @Test
    fun everyEditInRepeatedTextKeepsMarksFormatsAndDelaysOnTheirCharacters() = runComposeUiTest {
        val host = mountHost()
        val mismatches = mutableListOf<String>()

        for (text in listOf("aaaa", "日日日", "abab")) {
            val base = document(text)
            val composingTemp = if (text.any { it.code > 127 }) "に" else "?"

            for (at in 0..text.length) {
                val c = text[minOf(at, text.length - 1)].toString()
                val edit = TextRangeEdit(at, 0, c)
                val expected = reference(base, edit)
                val expectedText = edit.applyTo(text)

                val methods = listOf<Pair<String, Editor.() -> Unit>>(
                    "type" to {
                        select(at)
                        type(c)
                    },
                    "ime" to {
                        select(at)
                        compose(composingTemp)
                        commit(c)
                    },
                    "paste" to {
                        select(at)
                        paste(c)
                    },
                )
                for ((method, action) in methods) {
                    val actual = host.runEdit(base, expectedText = expectedText, act = action)
                    if (actual != expected) {
                        mismatches += "$text insert '$c' at $at via $method: expected=$expected actual=$actual"
                    }
                }
            }

            for (at in text.indices) {
                val r = text[(at + 1) % text.length].toString()
                val replaceEdit = TextRangeEdit(at, 1, r)
                val expectedReplace = reference(base, replaceEdit)
                val expectedReplaceText = replaceEdit.applyTo(text)

                val replaceMethods = listOf<Pair<String, Editor.() -> Unit>>(
                    "type" to {
                        select(at, at + 1)
                        type(r)
                    },
                    "ime" to {
                        select(at, at + 1)
                        compose(composingTemp)
                        commit(r)
                    },
                    "paste" to {
                        select(at, at + 1)
                        paste(r)
                    },
                )
                for ((method, action) in replaceMethods) {
                    val actual = host.runEdit(base, expectedText = expectedReplaceText, act = action)
                    if (actual != expectedReplace) {
                        mismatches += "$text replace at $at with '$r' via $method: expected=$expectedReplace actual=$actual"
                    }
                }

                val deleteEdit = TextRangeEdit(at, 1, "")
                val expectedDelete = reference(base, deleteEdit)
                val expectedDeleteText = deleteEdit.applyTo(text)

                val deleteMethods = listOf<Pair<String, Editor.() -> Unit>>(
                    "backspace" to {
                        select(at + 1)
                        backspace()
                    },
                    "deleteSurrounding" to {
                        select(at + 1)
                        deleteSurrounding(before = 1, after = 0)
                    },
                )
                for ((method, action) in deleteMethods) {
                    val actual = host.runEdit(base, expectedText = expectedDeleteText, act = action)
                    if (actual != expectedDelete) {
                        mismatches += "$text delete at $at via $method: expected=$expectedDelete actual=$actual"
                    }
                }
            }
        }

        assertEquals(emptyList(), mismatches, mismatches.joinToString("\n"))
    }

    private fun document(
        text: String,
        marks: List<IntRange> = text.indices.map { it..it },
    ): DeckDocument {
        val runs = buildList {
            if (text.isNotEmpty()) add(TextRun(text = text.substring(0, 1)))
            if (text.length >= 2) add(TextRun(text = text.substring(1, 2), weight = 700))
            if (text.length > 2) add(TextRun(text = text.substring(2)))
        }
        val seen = mutableMapOf<Char, Int>()
        val delays = text.mapIndexed { i, ch ->
            val occurrence = seen.getOrDefault(ch, 0)
            seen[ch] = occurrence + 1
            "$ch#$occurrence" to 100 + 10 * i
        }.toMap()
        val markNodes = marks.mapIndexed { index, range ->
            NodeSpec(
                id = "s1:mark-$index",
                mark = MarkPayload(anchor = HEADLINE, start = range.first, end = range.last + 1),
            )
        }
        return DeckDocument(
            id = "repeated-text-edit",
            title = "Repeated text edit",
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
                    ) + markNodes,
                ),
            ),
        )
    }

    private fun reference(doc: DeckDocument, edit: TextRangeEdit): DeckDocument {
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
            .apply { selectLocation("s1", 0) }
        val oldText = doc.headlineText()
        val finalText = edit.applyTo(oldText)
        assertTrue(controller.startInlineTextEdit(HEADLINE))
        controller.previewInlineTextEdits(listOf(edit), finalText)
        controller.saveInlineTextEdit()
        return controller.store.document
    }

    private fun ComposeUiTest.mountHost(): Host {
        val host = Host(this)
        setKeymapContent {
            CompositionLocalProvider(LocalClipboard provides host.clipboard) {
                InterceptPlatformTextInput(
                    PlatformTextInputInterceptor { request, next ->
                        host.latestRequest = request
                        next.startInputMethod(request)
                    },
                ) {
                    CiacolaJewelTheme(isDark = true) {
                        key(host.sessionId) {
                            host.controller?.let { controller ->
                                Box(Modifier.size(960.dp, 540.dp)) {
                                    DocumentStageDirectEditOverlay(
                                        controller = controller,
                                        stageScale = 0.5f,
                                        onRestoreStageFocus = { runCatching { host.stageFocus.requestFocus() } },
                                    ) {
                                        Box(
                                            Modifier
                                                .fillMaxSize()
                                                .focusRequester(host.stageFocus)
                                                .focusable()
                                                .testTag(STAGE),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        return host
    }

    private class Host(private val test: ComposeUiTest) {
        val clipboard = MutableClipboard()
        val stageFocus = FocusRequester()
        var sessionId by mutableStateOf(0)
        var controller by mutableStateOf<DocumentElementInspectorController?>(null)

        @Volatile
        var latestRequest: PlatformTextInputMethodRequest? = null

        fun runEdit(
            doc: DeckDocument,
            expectedText: String,
            act: Editor.() -> Unit,
        ): DeckDocument = with(test) {
            val activeController = DocumentElementInspectorController(
                DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded),
            ).apply { selectLocation("s1", 0) }
            runOnIdle {
                latestRequest = null
                controller = activeController
                sessionId += 1
                activeController.selectNode(HEADLINE)
            }
            onNodeWithTag(STAGE).requestFocus()
            onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
            waitUntil(conditionDescription = "inline editor and IME request ready", timeoutMillis = 10_000) {
                activeController.inlineEditingNodeId == HEADLINE && latestRequest != null
            }

            act(Editor(this, { checkNotNull(latestRequest) }, clipboard))
            waitUntil(conditionDescription = "field and document text match '$expectedText'", timeoutMillis = 5_000) {
                fieldText() == expectedText && activeController.store.document.headlineText() == expectedText
            }
            onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
            waitUntil(conditionDescription = "inline editing session ended", timeoutMillis = 5_000) {
                activeController.inlineEditingNodeId == null
            }
            activeController.store.document
        }

        private fun ComposeUiTest.fieldText(): String =
            onNodeWithTag(FIELD).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    }

    private class Editor(
        private val test: ComposeUiTest,
        private val inputMethod: () -> PlatformTextInputMethodRequest,
        private val clipboard: MutableClipboard,
    ) {
        fun select(start: Int, end: Int = start) = with(test) {
            onNodeWithTag(FIELD).performTextInputSelection(TextRange(start, end))
        }

        fun type(text: String) = with(test) {
            onNodeWithTag(FIELD).performTextInput(text)
        }

        fun compose(text: String) = with(test) {
            runOnIdle { inputMethod().onEditCommand(listOf(SetComposingTextCommand(text, 1))) }
        }

        fun commit(text: String) = with(test) {
            runOnIdle { inputMethod().onEditCommand(listOf(CommitTextCommand(text, 1))) }
        }

        fun paste(text: String) = with(test) {
            clipboard.text = text
            onNodeWithTag(FIELD).performSemanticsAction(SemanticsActions.PasteText)
        }

        fun backspace() = with(test) {
            onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Backspace) }
        }

        fun deleteSurrounding(before: Int, after: Int) = with(test) {
            runOnIdle {
                inputMethod().onEditCommand(listOf(DeleteSurroundingTextCommand(before, after)))
            }
        }
    }

    private class MutableClipboard : Clipboard {
        @Volatile
        var text: String = ""

        override suspend fun getClipEntry(): ClipEntry = ClipEntry(StringSelection(text))
        override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
        @Deprecated("Overrides deprecated Clipboard.nativeClipboard")
        override val nativeClipboard: Any get() = this
    }

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
    }
}

private fun DeckDocument.headlineText(): String =
    slides.first().nodes.first { it.id == "s1:headline" }.text!!.value.plainText
