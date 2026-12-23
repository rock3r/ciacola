package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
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
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextTokenizer
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every paste key keeps its paste when the session ends right after it, from a clipboard that is
 * slow to give its text, as one shared with another device can be. The in-place editor reads the
 * clipboard off the UI thread, and `Esc`, `⌘⏎` (`Ctrl+Enter`) and a blur wait for a paste that is
 * still reading. `InPlacePasteEscapeSpectreTest` checks `⌘V` then `Esc` in a real window.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class InPlacePasteEscapeTest {

    @Test
    fun escRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun shiftInsertRightBeforeEscKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            withKeyDown(Key.ShiftLeft) { pressKey(Key.Insert) }
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun thePasteKeyRightBeforeEscKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            pressKey(Key.Paste)
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun saveEditRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) }
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun aBlurRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
        onNodeWithTag(OTHER).requestFocus()
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun aSlowClipboardDoesNotHoldTheKeys() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 1_500)))
        val started = System.nanoTime()
        onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
        val pressMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(pressMs < 750, "⌘V returned after $pressMs ms: the clipboard was read on the UI thread")
        // Text that comes without a key (as from an input method) waits for the paste, then follows it.
        onNodeWithTag(FIELD).performTextInput("!")
        assertEquals("Hello", scene.liveText())
        waitUntil(conditionDescription = "the paste lands, then the typed text", timeoutMillis = 5_000) { scene.liveText() == "Hello world!" }
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world!", scene.savedText())
    }

    @Test
    fun aKeyPressedWhileAPasteReadsActsAfterIt() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            // The paste lands first; then Backspace removes its last character, as a typed key would follow it.
            pressKey(Key.Backspace)
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello worl", scene.savedText())
    }

    @Test
    fun aCaretMoveWhileAPasteReadsWaitsForIt() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            // The paste lands first, at the end; then the caret moves one back from there.
            pressKey(Key.DirectionLeft)
        }
        onNodeWithTag(FIELD).performTextInput("!")
        onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
        scene.awaitSessionEnd(this)
        assertEquals("Hello worl!d", scene.savedText())
    }

    @Test
    fun aSecondPasteSomewhereElseLandsThere() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 300), SlowText("X", 0)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.MoveHome)
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("XHello world", scene.savedText())
    }

    @Test
    fun undoWhileAPasteReadsActsAsWithAnInstantClipboard() {
        // Type X at the start, paste, then undo, with the paste still reading or already in.
        fun run(waitForThePaste: Boolean): String {
            var saved = ""
            runComposeUiTest {
                val scene = openEditor(FakeClipboard(SlowText("!", 400)))
                onNodeWithTag(FIELD).performKeyInput { pressKey(Key.MoveHome) }
                onNodeWithTag(FIELD).performTextInput("X")
                onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
                if (waitForThePaste) waitUntil(conditionDescription = "the paste lands", timeoutMillis = 5_000) { scene.liveText() == "X!Hello" }
                if (!waitForThePaste) assertEquals("XHello", scene.liveText())
                onNodeWithTag(FIELD).performKeyInput {
                    withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) }
                    pressKey(Key.Escape)
                }
                scene.awaitSessionEnd(this)
                saved = scene.savedText()
            }
            return saved
        }
        assertEquals(run(waitForThePaste = true), run(waitForThePaste = false))
    }

    @Test
    fun pastesLandInTheOrderTheyWereMade() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" one", 300), SlowText(" two", 0)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello one two", scene.savedText())
    }

    @Test
    fun typingAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        onNodeWithTag(FIELD).performTextInput("!")
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun aClipboardThatNeverAnswersEndsTheSessionAfterTheWait() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 8_000)))
        onNodeWithTag(FIELD).performTextInput("!")
        val started = System.nanoTime()
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        val waitedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals("Hello!", scene.savedText(), "the typed text is saved without the paste")
        assertTrue(waitedMs in PASTE_WAIT_MS..PASTE_WAIT_MS + 3_000, "Esc waited $waitedMs ms for the paste")
    }

    @Test
    fun aSlideChangeRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 200)))
        onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
        // A way out that cannot wait, as a slide change or a mode switch is.
        runOnIdle { scene.controller.saveInlineTextEdit() }
        assertEquals(null, scene.controller.inlineEditingNodeId)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun enterAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
            pressKey(Key.Enter)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello world", scene.savedText())
    }

    @Test
    fun undoAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performTextInput("!")
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
            withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) }
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello! world", scene.savedText())
    }

    @Test
    fun boldAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" world", 400)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
            // At the caret, ⌘B would make the text put in next (the paste) bold.
            withKeyDown(PrimaryModifierKey) { pressKey(Key.B) }
        }
        scene.awaitSessionEnd(this)
        assertEquals(TextPayload(value = RichTextValue.Plain("Hello world")), scene.savedPayload())
    }

    @Test
    fun aBlurRightAfterAPasteReplacesTheSelection() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText("y", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            selectLastThree()
            primaryPaste()
        }
        onNodeWithTag(OTHER).requestFocus()
        scene.awaitSessionEnd(this)
        assertEquals("Hey", scene.savedText())
    }

    @Test
    fun escRightAfterAPasteReplacesTheSelection() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText("y", 200)))
        onNodeWithTag(FIELD).performKeyInput {
            selectLastThree()
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hey", scene.savedText())
    }

    @Test
    fun twoPastesOverASelectionReplaceItOnceThenFollow() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText("y", 300), SlowText("!", 0)))
        onNodeWithTag(FIELD).performKeyInput {
            selectLastThree()
            primaryPaste()
            primaryPaste()
        }
        onNodeWithTag(OTHER).requestFocus()
        scene.awaitSessionEnd(this)
        assertEquals("Hey!", scene.savedText())
    }

    @Test
    fun windowsAndOldMacLineEndsPasteAsPlainNewLines() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" one\r\ntwo\rthree", 0)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello one\ntwo\nthree", scene.savedText())
    }

    @Test
    fun softLineBreaksFromSlideAppsPasteAsNewLines() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(SlowText(" one\u000Btwo\u2028three\u2029four", 0)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello one\ntwo\nthree\nfour", scene.savedText())
        assertEquals(4, TextTokenizer.tokenizeForDelivery(scene.savedText(), DeliveryBy.Paragraph).size, "each line is a piece to reveal")
    }

    private class Scene(val controller: DocumentElementInspectorController, val liveText: () -> String) {
        fun savedPayload(): TextPayload = controller.store.document.slides.first().nodes.first { it.id == HEADLINE }.text!!

        fun savedText(): String = savedPayload().value.plainText

        fun awaitSessionEnd(test: ComposeUiTest) {
            test.waitUntil(conditionDescription = "the session ends", timeoutMillis = 15_000) { controller.inlineEditingNodeId == null }
            test.waitForIdle()
        }
    }

    private fun ComposeUiTest.openEditor(clipboard: Clipboard): Scene {
        val doc = DeckDocument(
            id = "paste-escape",
            title = "Paste then Esc",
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
                            text = TextPayload(value = RichTextValue.Plain("Hello")),
                        ),
                    ),
                ),
            ),
        )
        val controller = DocumentElementInspectorController(DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)).apply { selectLocation("s1", 0) }
        val stageFocus = FocusRequester()
        setKeymapContent {
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                CiacolaJewelTheme(isDark = true) {
                    Column {
                        Box(Modifier.size(960.dp, 540.dp)) {
                            DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f, onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }) {
                                Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
                            }
                        }
                        // Somewhere else in the window to move the keyboard to.
                        Box(Modifier.size(40.dp).focusable().testTag(OTHER))
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { controller.selectNode(HEADLINE) }
        waitForIdle()
        onNodeWithTag(STAGE).requestFocus()
        onNodeWithTag(STAGE).performKeyInput { pressKey(Key.Enter) }
        waitUntil(conditionDescription = "the in-place editor opens", timeoutMillis = 10_000) { controller.inlineEditingNodeId == HEADLINE }
        waitForIdle()
        // The caret starts at the end.
        return Scene(controller) { controller.inlineEditingPayload()?.value?.plainText.orEmpty() }
    }

    /** Selects "llo" of "Hello", from the caret at the end. */
    private fun KeyInjectionScope.selectLastThree() = withKeyDown(Key.ShiftLeft) { repeat(3) { pressKey(Key.DirectionLeft) } }

    private fun KeyInjectionScope.primaryPaste() = withKeyDown(PrimaryModifierKey) { pressKey(Key.V) }

    /** A clipboard that gives [entries] in turn, then the last one again. */
    private class FakeClipboard(private vararg val entries: Transferable) : Clipboard {
        private var next = 0
        override suspend fun getClipEntry(): ClipEntry = ClipEntry(entries[minOf(next++, entries.lastIndex)])
        override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
        override val nativeClipboard: Any get() = this
    }

    /** Text that the clipboard gives only after [delayMs], as a clipboard shared with another device can. */
    private class SlowText(private val text: String, private val delayMs: Long) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.stringFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.stringFlavor
        override fun getTransferData(flavor: DataFlavor): Any {
            if (flavor != DataFlavor.stringFlavor) throw UnsupportedFlavorException(flavor)
            if (delayMs > 0) Thread.sleep(delayMs)
            return text
        }
    }

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
        const val OTHER = "test-other"
    }
}
