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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun shiftInsertRightBeforeEscKeepsThePaste() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                withKeyDown(Key.ShiftLeft) { pressKey(Key.Insert) }
                pressKey(Key.Escape)
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun thePasteKeyRightBeforeEscKeepsThePaste() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                pressKey(Key.Paste)
                pressKey(Key.Escape)
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun saveEditRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                withKeyDown(PrimaryModifierKey) { pressKey(Key.Enter) }
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aBlurRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
            onNodeWithTag(OTHER).requestFocus()
            waitForIdle()
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aSlowClipboardDoesNotHoldTheKeys() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            val started = System.nanoTime()
            onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
            val pressMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(pressMs < 500, "⌘V returned after $pressMs ms: the clipboard was read on the UI thread")
            // Text that comes without a key (as from an input method) waits for the paste, then follows it.
            onNodeWithTag(FIELD).performTextInput("!")
            assertEquals("Hello", scene.liveText())
            text.release()
            waitUntil(conditionDescription = "the paste lands, then the typed text", timeoutMillis = 5_000) { scene.liveText() == "Hello world!" }
            onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
            scene.awaitSessionEnd(this)
            assertEquals("Hello world!", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aKeyPressedWhileAPasteReadsActsAfterIt() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                // Release shortly after the read starts so Backspace enters awaitBlocking() on the UI thread.
                text.releaseAfterReadStarts(delayMs = 30)
                // The paste lands first; then Backspace removes its last character, as a typed key would follow it.
                pressKey(Key.Backspace)
                pressKey(Key.Escape)
            }
            scene.awaitSessionEnd(this)
            assertEquals("Hello worl", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aCaretMoveWhileAPasteReadsWaitsForIt() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                text.releaseAfterReadStarts(delayMs = 30)
                // The paste lands first, at the end; then the caret moves one back from there.
                pressKey(Key.DirectionLeft)
            }
            onNodeWithTag(FIELD).performTextInput("!")
            onNodeWithTag(FIELD).performKeyInput { pressKey(Key.Escape) }
            scene.awaitSessionEnd(this)
            assertEquals("Hello worl!d", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aSecondPasteSomewhereElseLandsThere() = runComposeUiTest {
        val first = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(first, GatedText("X", initiallyOpen = true)))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                first.releaseAfterReadStarts(delayMs = 30)
                pressKey(Key.MoveHome)
                primaryPaste()
                pressKey(Key.Escape)
            }
            scene.awaitSessionEnd(this)
            assertEquals("XHello world", scene.savedText())
        } finally {
            first.release()
        }
    }

    @Test
    fun undoWhileAPasteReadsActsAsWithAnInstantClipboard() {
        // Type X at the start, paste, then undo, with the paste still reading or already in.
        fun run(waitForThePaste: Boolean): String {
            var saved = ""
            val text = GatedText("!")
            try {
                runComposeUiTest {
                    val scene = openEditor(FakeClipboard(text))
                    onNodeWithTag(FIELD).performKeyInput { pressKey(Key.MoveHome) }
                    onNodeWithTag(FIELD).performTextInput("X")
                    onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
                    if (waitForThePaste) {
                        text.release()
                        waitUntil(conditionDescription = "the paste lands", timeoutMillis = 5_000) { scene.liveText() == "X!Hello" }
                    } else {
                        assertEquals("XHello", scene.liveText())
                        text.releaseAfterReadStarts(delayMs = 30)
                    }
                    onNodeWithTag(FIELD).performKeyInput {
                        withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) }
                        pressKey(Key.Escape)
                    }
                    scene.awaitSessionEnd(this)
                    saved = scene.savedText()
                }
            } finally {
                text.release()
            }
            return saved
        }
        assertEquals(run(waitForThePaste = true), run(waitForThePaste = false))
    }

    @Test
    fun pastesLandInTheOrderTheyWereMade() = runComposeUiTest {
        val first = GatedText(" one")
        try {
            val scene = openEditor(FakeClipboard(first, GatedText(" two", initiallyOpen = true)))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                primaryPaste()
                pressKey(Key.Escape)
            }
            first.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello one two", scene.savedText())
        } finally {
            first.release()
        }
    }

    @Test
    fun typingAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
            }
            onNodeWithTag(FIELD).performTextInput("!")
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun aClipboardThatNeverAnswersEndsTheSessionAfterTheWait() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            inPlacePasteWaitMs = 150L
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performTextInput("!")
            val started = System.nanoTime()
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
            }
            scene.awaitSessionEnd(this)
            val waitedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals("Hello!", scene.savedText(), "the typed text is saved without the paste")
            assertTrue(waitedMs in 140L..2_500L, "Esc waited $waitedMs ms for the paste")
        } finally {
            inPlacePasteWaitMs = PASTE_WAIT_MS
            text.release()
        }
    }

    @Test
    fun aSlideChangeRightAfterAPasteKeepsThePaste() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput { primaryPaste() }
            // A way out that cannot wait, as a slide change or a mode switch is.
            runOnIdle {
                text.releaseAfterReadStarts(delayMs = 30)
                scene.controller.saveInlineTextEdit()
            }
            assertEquals(null, scene.controller.inlineEditingNodeId)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun enterAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
                pressKey(Key.Enter)
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun undoAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performTextInput("!")
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
                withKeyDown(PrimaryModifierKey) { pressKey(Key.Z) }
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hello! world", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun boldAfterEscWhileAPasteLandsIsDropped() = runComposeUiTest {
        val text = GatedText(" world")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                primaryPaste()
                pressKey(Key.Escape)
                // At the caret, ⌘B would make the text put in next (the paste) bold.
                withKeyDown(PrimaryModifierKey) { pressKey(Key.B) }
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals(TextPayload(value = RichTextValue.Plain("Hello world")), scene.savedPayload())
        } finally {
            text.release()
        }
    }

    @Test
    fun aBlurRightAfterAPasteReplacesTheSelection() = runComposeUiTest {
        val text = GatedText("y")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                selectLastThree()
                primaryPaste()
            }
            onNodeWithTag(OTHER).requestFocus()
            waitForIdle()
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hey", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun escRightAfterAPasteReplacesTheSelection() = runComposeUiTest {
        val text = GatedText("y")
        try {
            val scene = openEditor(FakeClipboard(text))
            onNodeWithTag(FIELD).performKeyInput {
                selectLastThree()
                primaryPaste()
                pressKey(Key.Escape)
            }
            text.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hey", scene.savedText())
        } finally {
            text.release()
        }
    }

    @Test
    fun twoPastesOverASelectionReplaceItOnceThenFollow() = runComposeUiTest {
        val first = GatedText("y")
        try {
            val scene = openEditor(FakeClipboard(first, GatedText("!", initiallyOpen = true)))
            onNodeWithTag(FIELD).performKeyInput {
                selectLastThree()
                primaryPaste()
                primaryPaste()
            }
            onNodeWithTag(OTHER).requestFocus()
            waitForIdle()
            first.release()
            scene.awaitSessionEnd(this)
            assertEquals("Hey!", scene.savedText())
        } finally {
            first.release()
        }
    }

    @Test
    fun windowsAndOldMacLineEndsPasteAsPlainNewLines() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(GatedText(" one\r\ntwo\rthree", initiallyOpen = true)))
        onNodeWithTag(FIELD).performKeyInput {
            primaryPaste()
            pressKey(Key.Escape)
        }
        scene.awaitSessionEnd(this)
        assertEquals("Hello one\ntwo\nthree", scene.savedText())
    }

    @Test
    fun softLineBreaksFromSlideAppsPasteAsNewLines() = runComposeUiTest {
        val scene = openEditor(FakeClipboard(GatedText(" one\u000Btwo\u2028three\u2029four", initiallyOpen = true)))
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

        @Deprecated("Overrides deprecated Clipboard.nativeClipboard")
        override val nativeClipboard: Any get() = this
    }

    /**
     * Text that the clipboard holds behind a latch until [release] is called, as a clipboard shared
     * with another device can stall. A safety timeout ensures a failed test cannot block forever.
     */
    private class GatedText(private val text: String, initiallyOpen: Boolean = false) : Transferable {
        private val readStarted = CountDownLatch(1)
        private val gate = CountDownLatch(if (initiallyOpen) 0 else 1)

        fun release() = gate.countDown()

        /**
         * Releases [gate] on a daemon thread shortly after the clipboard read begins, for paths
         * that call `awaitBlocking()` synchronously on the UI thread.
         */
        fun releaseAfterReadStarts(delayMs: Long = 30) {
            Thread({
                readStarted.await(5, TimeUnit.SECONDS)
                if (delayMs > 0) Thread.sleep(delayMs)
                release()
            }, "paste-gate-releaser").apply {
                isDaemon = true
                start()
            }
        }

        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.stringFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.stringFlavor
        override fun getTransferData(flavor: DataFlavor): Any {
            if (flavor != DataFlavor.stringFlavor) throw UnsupportedFlavorException(flavor)
            readStarted.countDown()
            gate.await(5, TimeUnit.SECONDS)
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
