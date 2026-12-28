package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.MarkPayload
import dev.sebastiano.ciacola.document.MarkStyles
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * A deck mark from the floating text toolbar in a real Studio window, in dark and light (#162,
 * phase 4). The `text-marks` sample deck opens; a real double-click edits its title, real keys
 * select the last word, and real clicks on the toolbar's Marks menu put a box around it. The edit
 * stays open, `Esc` keeps the box, and one `⌘Z` (`Ctrl+Z`) takes it back.
 *
 * Crops of the window around the title and the toolbar (and the open menu) are saved as evidence;
 * their paths are printed as `TEXT_MARKS_EVIDENCE`. Set `CIACOLA_TEXT_MARKS_EVIDENCE_DIR` to save
 * them somewhere else.
 */
class InPlaceTextMarksSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aBoxFromTheToolbarInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.StageDark, "dark")
    }

    @Test
    fun aBoxFromTheToolbarInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) {
        drive(DeckThemePreset.KeynoteLight, "light")
    }

    private fun sampleDeck(): DeckDocument {
        val file = listOf(File("docs/decks/text-marks.deck.json"), File("../docs/decks/text-marks.deck.json")).first { it.isFile }
        return checkNotNull((DeckDocumentCodec.decode(file.readText()) as? DeckDecodeResult.Success)?.document) { "the sample deck decodes" }
    }

    private suspend fun drive(preset: DeckThemePreset, themeName: String) {
        val studio = qa.launchStudio(
            preset = preset,
            worker = "text-marks-$themeName",
            documentFactory = { sampleDeck() to deckSpecimens { } },
        )
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val before = marks()
            val titleBounds = checkNotNull(stageText(TITLE, exact = true).boundsOnScreen)
            for (attempt in 1..3) {
                val title = stageText(TITLE, exact = true).centerOnScreen
                awtClick(title, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                delay(60)
                awtClick(title, buttonMask = InputEvent.BUTTON1_DOWN_MASK)
                val opened = runCatching { automator.waitForNode(tag = "ciacola-doc-inline-text-editor", timeout = 3.seconds) }.isSuccess
                if (opened) break
                check(attempt < 3) { "a double-click on the title opens the in-place editor" }
                delay(500)
            }
            automator.waitUntil(description = "in-place editor focused", timeout = 5.seconds) {
                automator.findOneByTestTag(FIELD)?.isFocused == true
            }
            delay(120)

            // Select the last word, "attention", with real Shift+Left presses from the end.
            tap(KeyEvent.VK_END)
            withHeldKey(KeyEvent.VK_SHIFT) { repeat(WORD.length) { tap(KeyEvent.VK_LEFT) } }
            automator.waitForNode(tag = TOOLBAR, timeout = 5.seconds)
            settle()

            openMarksMenu()
            saveCrop(themeName, "1-marks-open", titleBounds, "$TOOLBAR-marks-popup")
            automator.click(menuItem("Box"))
            val box = MarkPayload(anchor = TITLE_ID, start = TITLE.length - WORD.length, end = TITLE.length, style = MarkStyles.BOX)
            automator.waitUntil(description = "a box covers the word", timeout = 5.seconds) {
                marks().toSet() == before.toSet() + box
            }
            assertEquals(TITLE_ID, elementController.inlineEditingNodeId, "the mark keeps the edit open")
            settle()
            saveCrop(themeName, "2-box-editing", titleBounds)

            tap(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "in-place editor closed by Esc", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-doc-inline-text-editor") == null
            }
            settle()
            assertEquals(before.toSet() + box, marks().toSet(), "Esc keeps the box")
            saveCrop(themeName, "3-box-after", titleBounds)

            primary(KeyEvent.VK_Z)
            automator.waitUntil(description = "one undo takes the box back", timeout = 5.seconds) { marks() == before }
        }
    }

    private fun QaStudio.marks(): List<MarkPayload> =
        store.document.slides.first().nodes.mapNotNull { it.mark }.filter { it.anchor == TITLE_ID }

    /** Opens the toolbar's Marks menu; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.openMarksMenu() {
        for (attempt in 1..3) {
            automator.click(checkNotNull(automator.findOneByTestTag("$TOOLBAR-marks")) { "the toolbar has Marks" })
            settle()
            if (runCatching { automator.waitForNode(tag = "$TOOLBAR-marks-popup", timeout = 2.seconds) }.isSuccess) return
            check(attempt < 3) { "the Marks menu opens" }
            delay(300)
        }
    }

    private suspend fun QaStudio.menuItem(label: String): AutomatorNode {
        var found: AutomatorNode? = null
        automator.waitUntil(description = "the Marks menu offers $label", timeout = 5.seconds) {
            val popup = automator.findOneByTestTag("$TOOLBAR-marks-popup")?.boundsOnScreen
            found = automator.findByText(label, true).firstOrNull { popup != null && popup.contains(it.centerOnScreen) }
            found != null
        }
        return checkNotNull(found)
    }

    /** Saves a crop of the window around [text], the toolbar and the popup tagged [popupTag], read at this moment. */
    private suspend fun QaStudio.saveCrop(themeName: String, phase: String, text: Rectangle, popupTag: String? = null) {
        val area = Rectangle(text)
        automator.findOneByTestTag(TOOLBAR)?.boundsOnScreen?.let(area::add)
        popupTag?.let { automator.findOneByTestTag(it)?.boundsOnScreen }?.let(area::add)
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Double) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - 40.0).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - 40.0).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + 40.0).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + 40.0).coerceIn(top + 1, image.height)
        val dir = System.getenv("CIACOLA_TEXT_MARKS_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        val file = File(dir, "text-marks-$themeName-$phase.png").also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("TEXT_MARKS_EVIDENCE ${file.absolutePath}")
    }

    private suspend fun QaStudio.primary(keyCode: Int) =
        withHeldKey(if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL) { tap(keyCode) }

    private suspend fun QaStudio.tap(keyCode: Int) {
        awtKey(pressed = true, keyCode = keyCode)
        delay(24)
        awtKey(pressed = false, keyCode = keyCode)
        delay(40)
    }

    private companion object {
        const val TITLE_ID = "title"
        const val TITLE = "Marks draw attention"
        const val WORD = "attention"
        const val FIELD = "ciacola-doc-inline-text-field"
        const val TOOLBAR = "ciacola-text-toolbar"
    }
}
