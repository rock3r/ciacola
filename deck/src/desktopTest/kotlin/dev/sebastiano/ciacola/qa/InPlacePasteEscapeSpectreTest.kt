package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * `⌘V` (`Ctrl+V`) or `Shift+Insert`, and then `Esc`, in the in-place editor keep the paste, in a
 * real Studio window.
 *
 * Here the clipboard takes 150 ms to give its text, as one that fetches it from another device
 * does, and `Esc` comes 40 ms after the paste. The paste reads the text on a background thread and
 * puts it in later. `Esc` used to save and close the session first, and the deck kept its old
 * text; now it waits for the paste to land. The test repeats this while busy threads load every core.
 *
 * Real AWT key events go through the event queue on the event thread. The test puts its own text
 * on the system clipboard and puts the old contents back at the end.
 */
class InPlacePasteEscapeSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aPasteRightBeforeEscIsKept(): Unit = pasteThenEscape(worker = "paste-escape", rounds = ROUNDS, modifierKey = PRIMARY, pasteKey = KeyEvent.VK_V)

    /** `Shift+Insert`, the other paste key of a text field, takes the same path as `⌘V`. */
    @Test
    fun aShiftInsertPasteRightBeforeEscIsKept(): Unit =
        pasteThenEscape(worker = "paste-escape-insert", rounds = 3, modifierKey = KeyEvent.VK_SHIFT, pasteKey = KeyEvent.VK_INSERT)

    private fun pasteThenEscape(worker: String, rounds: Int, modifierKey: Int, pasteKey: Int): Unit = runSpectreTest(timeout = 120.seconds) {
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            worker = worker,
            documentFactory = { sampleDeck() to deckSpecimens { } },
        )
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        val previousClip: Transferable? = runCatching { clipboard.getContents(null) }.getOrNull()
        val load = CpuLoad()
        try {
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 0)
                openByDoubleClick()
                clipboard.setContents(SlowText(PASTED), null)
                load.start()
                val lost = mutableListOf<String>()
                for (round in 1..rounds) {
                    if (round > 1) openWithEnter()
                    val before = title()
                    tap(KeyEvent.VK_END)
                    awtKey(pressed = true, keyCode = modifierKey)
                    awtKey(pressed = true, keyCode = pasteKey)
                    awtKey(pressed = false, keyCode = pasteKey)
                    awtKey(pressed = false, keyCode = modifierKey)
                    delay(GAP_MS)
                    awtKey(pressed = true, keyCode = KeyEvent.VK_ESCAPE)
                    awtKey(pressed = false, keyCode = KeyEvent.VK_ESCAPE)
                    automator.waitUntil(description = "Esc ends the session", timeout = 10.seconds) {
                        elementController.inlineEditingNodeId == null
                    }
                    automator.waitForIdle()
                    val after = title()
                    if (after != before + PASTED) lost += "round $round: \"$before\" became \"$after\""
                }
                load.stop()
                println("PASTE_ESCAPE worker=$worker rounds=$rounds lost=${lost.size}")
                lost.forEach { println("PASTE_ESCAPE $it") }
                assertEquals(emptyList(), lost, "Esc right after a paste keeps the paste")
            }
        } finally {
            load.stop()
            previousClip?.let { runCatching { clipboard.setContents(it, null) } }
        }
    }

    private fun sampleDeck(): DeckDocument {
        val file = listOf(File("docs/decks/text-marks.deck.json"), File("../docs/decks/text-marks.deck.json")).first { it.isFile }
        return checkNotNull((DeckDocumentCodec.decode(file.readText()) as? DeckDecodeResult.Success)?.document) { "the sample deck decodes" }
    }

    private fun QaStudio.title(): String =
        store.document.slides.first().nodes.first { it.id == TITLE_ID }.text!!.value.plainText

    private suspend fun QaStudio.openByDoubleClick() {
        for (attempt in 1..3) {
            // A window that another test leaves on screen can take a click: try again.
            val opened = runCatching {
                val title = stageText(TITLE, exact = true).centerOnScreen
                awtClick(title, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                delay(60)
                awtClick(title, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                automator.waitForNode(tag = EDITOR, timeout = 3.seconds)
            }.isSuccess
            if (opened) break
            check(attempt < 3) { "a double-click on the title opens the in-place editor" }
            delay(500)
        }
        awaitFieldFocus()
    }

    /** Esc leaves the node selected and gives the stage the keyboard back, so Enter edits it again. */
    private suspend fun QaStudio.openWithEnter() {
        automator.waitUntil(description = "the stage has the keyboard", timeout = 10.seconds) {
            automator.findOneByTestTag("ciacola-review-stage")?.isFocused == true
        }
        tap(KeyEvent.VK_ENTER)
        automator.waitForNode(tag = EDITOR, timeout = 10.seconds)
        awaitFieldFocus()
    }

    private suspend fun QaStudio.awaitFieldFocus() {
        automator.waitUntil(description = "in-place editor focused", timeout = 10.seconds) {
            automator.findOneByTestTag(FIELD)?.isFocused == true
        }
        automator.waitForIdle()
    }

    private suspend fun QaStudio.tap(keyCode: Int) {
        awtKey(pressed = true, keyCode = keyCode)
        awtKey(pressed = false, keyCode = keyCode)
        delay(20)
    }

    /** Text that the clipboard gives only after [SLOW_CLIPBOARD_MS], as a clipboard shared with another device can. */
    private class SlowText(private val text: String) : Transferable {
        override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.stringFlavor)
        override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor == DataFlavor.stringFlavor
        override fun getTransferData(flavor: DataFlavor): Any {
            if (flavor != DataFlavor.stringFlavor) throw UnsupportedFlavorException(flavor)
            Thread.sleep(SLOW_CLIPBOARD_MS)
            return text
        }
    }

    /** Busy threads on every core, so the UI thread and the clipboard read both run late. */
    private class CpuLoad {
        @Volatile private var running = false
        private val threads = mutableListOf<Thread>()

        fun start() {
            running = true
            repeat(Runtime.getRuntime().availableProcessors() * 2) { i ->
                threads += Thread {
                    var x = 0L
                    while (running) x += System.nanoTime() % 7
                    if (x == 42L) println()
                }.apply { isDaemon = true; name = "paste-escape-load-$i"; start() }
            }
        }

        fun stop() {
            running = false
            threads.forEach { it.join(2_000) }
            threads.clear()
        }
    }

    private companion object {
        const val ROUNDS = 10
        const val SLOW_CLIPBOARD_MS = 150L
        const val GAP_MS = 40L
        const val PASTED = "x"
        const val TITLE_ID = "title"
        const val TITLE = "Marks draw attention"
        const val EDITOR = "ciacola-doc-inline-text-editor"
        const val FIELD = "ciacola-doc-inline-text-field"
        val PRIMARY = if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL
    }
}
