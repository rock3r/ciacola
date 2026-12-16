package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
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
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `⌘V` (`Ctrl+V`) and then `Esc` at once keep the paste, from a clipboard that takes 200 ms to give
 * its text. The text field's own paste reads the clipboard on a background thread, so `Esc` used to
 * save the session before the paste landed, and the deck kept its old text. The in-place editor now pastes the keymap's paste keys itself,
 * on the UI thread. `InPlacePasteEscapeSpectreTest` checks the same in a real window.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class InPlacePasteEscapeTest {

    @Test
    fun escRightAfterAPasteKeepsThePaste() = runComposeUiTest {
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
        val clipboard = object : Clipboard {
            override suspend fun getClipEntry(): ClipEntry = ClipEntry(SlowText(" world"))
            override suspend fun setClipEntry(clipEntry: ClipEntry?) = Unit
            override val nativeClipboard: Any get() = this
        }
        val stageFocus = FocusRequester()
        setKeymapContent {
            CompositionLocalProvider(LocalClipboard provides clipboard) {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(960.dp, 540.dp)) {
                        DocumentStageDirectEditOverlay(controller = controller, stageScale = 0.5f, onRestoreStageFocus = { runCatching { stageFocus.requestFocus() } }) {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(STAGE))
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
        waitUntil(conditionDescription = "the in-place editor opens", timeoutMillis = 10_000) { controller.inlineEditingNodeId == HEADLINE }
        waitForIdle()

        // The caret starts at the end. Paste and leave with nothing in between.
        val primary = if (DocumentElementAuthoringOps.isMacOs()) Key.MetaLeft else Key.CtrlLeft
        onNodeWithTag(FIELD).performKeyInput {
            withKeyDown(primary) { pressKey(Key.V) }
            pressKey(Key.Escape)
        }
        waitUntil(conditionDescription = "Esc ends the session", timeoutMillis = 10_000) { controller.inlineEditingNodeId == null }
        waitForIdle()

        val saved = controller.store.document.slides.first().nodes.first { it.id == HEADLINE }.text!!.value.plainText
        assertEquals("Hello world", saved)
    }

    /** Text that the clipboard gives only after a while, as a clipboard shared with another device can. */
    private class SlowText(private val text: String) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.stringFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.stringFlavor
        override fun getTransferData(flavor: DataFlavor): Any {
            if (flavor != DataFlavor.stringFlavor) throw UnsupportedFlavorException(flavor)
            Thread.sleep(200)
            return text
        }
    }

    private companion object {
        const val HEADLINE = "s1:headline"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val STAGE = "test-stage-root"
    }
}
