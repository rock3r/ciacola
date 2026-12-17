package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.studio.showSlide
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.jetbrains.skiko.hostOs
import org.junit.Rule

/**
 * The App Bar's Undo and Redo in a real Studio window on the foundation sample deck.
 *
 * Crops go to `CIACOLA_UNDO_EVIDENCE_DIR` when set, else to the QA evidence directory; each path is
 * printed as `APP_BAR_UNDO_EVIDENCE`.
 */
class AppBarUndoSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }

    /** Saves the part of the window in [region] (screen coordinates) as `[name].png`. */
    private suspend fun QaStudio.crop(name: String, region: Rectangle) {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val scale = image.width.toDouble() / width
        val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (region.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (region.height * scale).toInt().coerceIn(1, image.height - y)
        val dir = System.getenv("CIACOLA_UNDO_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(image.getSubimage(x, y, w, h), "png", file)
        println("APP_BAR_UNDO_EVIDENCE ${file.absolutePath}")
    }

    /** The App Bar, the stage and the inspector: what the author sees change. */
    private fun studioRegion(): Rectangle = bounds("ciacola-studio-app-bar").union(bounds("ciacola-preview-viewport"))
        .union(bounds("ciacola-doc-text-value-input"))

    private fun QaStudio.textOf(id: String): String? =
        store.document.slides.flatMap { it.nodes }.firstOrNull { it.id == id }?.text?.value?.plainText

    /** Presses [keyCode] with the platform's primary modifier (`⌘` on macOS, `Ctrl` elsewhere). */
    private suspend fun QaStudio.chord(keyCode: Int) {
        val primary = if (hostOs.isMacOS) KeyEvent.VK_META else KeyEvent.VK_CONTROL
        val keys = inputFor(window)
        keys.keyPress(primary)
        try {
            delay(30)
            keys.tap(keyCode)
        } finally {
            keys.keyRelease(primary)
        }
        settle()
    }

    @Test
    fun appBarUndoWhileTypingInTheTextFieldPutsTheTextBackAndAddsNoUndoStep(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "app-bar-undo-typing", deckId = "foundation")) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            automator.click(stageText("FOUNDATION / PROVISIONAL", exact = true))
            settle()
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds)
            val original = textOf(EYEBROW)

            automator.click(automator.waitForNode(tag = "ciacola-doc-text-value-input", timeout = 10.seconds))
            settle()
            chord(KeyEvent.VK_A)
            val keys = inputFor(window)
            for (key in listOf(KeyEvent.VK_T, KeyEvent.VK_Y, KeyEvent.VK_P, KeyEvent.VK_E, KeyEvent.VK_D)) {
                keys.tap(key)
                delay(40)
            }
            settle()
            assertEquals("typed", textOf(EYEBROW), "typing edits the slide live")
            crop("typing-1-before-app-bar-undo", studioRegion())

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-undo", timeout = 5.seconds))
            settle()
            delay(300)
            settle()
            crop("typing-2-after-app-bar-undo", studioRegion())

            assertEquals(original, textOf(EYEBROW), "App Bar Undo puts the text back, as ⌘Z in the field does")
            assertEquals(emptyList(), store.undoHistoryLabels(), "App Bar Undo adds no undo step")
        }
    }

    @Test
    fun appBarUndoOfADeleteOnAnotherSlideShowsThatSlideAndSelectsTheElement(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "app-bar-undo-reveal", deckId = "foundation")) {
            onUi { studioWorkspace.activeTab = StudioInspectorTab.Design }
            settle()
            automator.click(stageText("FOUNDATION / PROVISIONAL", exact = true))
            settle()
            automator.waitUntil(description = "the stage holds the keyboard", timeout = 5.seconds) { review.stageHasFocus }
            automator.pressKey(KeyEvent.VK_DELETE)
            automator.waitUntil(description = "Delete removes the eyebrow", timeout = 5.seconds) { textOf(EYEBROW) == null }

            onUi { studioWorkspace.showSlide(OTHER_SLIDE) }
            automator.waitUntil(description = "the stage shows the other slide", timeout = 10.seconds) {
                studioWorkspace.timelineController.currentPresentedSlideId == OTHER_SLIDE && elementController.activeSlideId == OTHER_SLIDE
            }
            settle()
            delay(400)
            val region = bounds("ciacola-studio-app-bar").union(bounds("ciacola-preview-viewport"))
            crop("reveal-1-before-app-bar-undo", region)

            automator.click(automator.waitForNode(tag = "ciacola-app-bar-undo", timeout = 5.seconds))
            automator.waitUntil(description = "Undo shows the slide it changed", timeout = 10.seconds) {
                studioWorkspace.timelineController.currentPresentedSlideId == BEATS && elementController.activeSlideId == BEATS
            }
            settle()
            delay(400)
            settle()
            crop("reveal-2-after-app-bar-undo", region)

            assertEquals("FOUNDATION / PROVISIONAL", textOf(EYEBROW), "Undo brings the element back")
            assertEquals(setOf(EYEBROW), elementController.selectedNodeIds, "Undo selects the element it brought back")
            stageText("FOUNDATION / PROVISIONAL", exact = true)
        }
    }

    private companion object {
        const val BEATS = "beats"
        const val OTHER_SLIDE = "highlighted-code"
        const val EYEBROW = "s1:eyebrow"
    }
}
