package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.studio.LAST_PLAYING_SLIDE_MESSAGE
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioNoticeBannerLabels
import dev.sebastiano.ciacola.studio.duplicateSlide
import dev.sebastiano.ciacola.studio.setSlideSkipped
import dev.sebastiano.ciacola.studio.showDeckOpenFailed
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * Undo, Redo and errors in a real Studio window, in the dark and the light theme (#508):
 * - after an edit and an Undo, no toast shows on the stage, and the App Bar Undo and Redo tooltips
 *   name the change with the keymap's shortcut;
 * - skipping the last slide that plays shows a warning banner under the App Bar;
 * - a deck that does not open shows an error banner, which stays until its close button.
 *
 * Crops go to `CIACOLA_508_EVIDENCE_DIR` when set, else to the QA evidence directory; each path is
 * printed as `UNDO_FEEDBACK_EVIDENCE`.
 */
class UndoFeedbackSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun bounds(tag: String): Rectangle = checkNotNull(qa.automator.findOneByTestTag(tag)?.boundsOnScreen) { "no $tag" }

    private suspend fun QaStudio.crop(name: String, region: Rectangle?) {
        val image = screenshot(window)
        val (origin, width) = runOnEdt {
            val layer = checkNotNull(findSkiaLayer(window)) { "no Compose surface in the window" }
            layer.locationOnScreen to layer.width
        }
        val scale = image.width.toDouble() / width
        val out: BufferedImage = if (region == null) {
            image
        } else {
            val x = ((region.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
            val y = ((region.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
            val w = (region.width * scale).toInt().coerceIn(1, image.width - x)
            val h = (region.height * scale).toInt().coerceIn(1, image.height - y)
            image.getSubimage(x, y, w, h)
        }
        val dir = System.getenv("CIACOLA_508_EVIDENCE_DIR")?.let(::File) ?: evidenceDir
        dir.mkdirs()
        val file = File(dir, "$name.png")
        ImageIO.write(out, "png", file)
        println("UNDO_FEEDBACK_EVIDENCE ${file.absolutePath}")
    }

    /** Hovers [tag] and returns the tooltip's description and shortcut, cropping the bar with the tooltip as [evidence]. */
    private suspend fun QaStudio.hoverTooltip(tag: String, evidence: String): Pair<String?, String?> {
        val target = bounds(tag)
        val input = inputFor(window)
        input.mouseMove(target.x + target.width / 2, target.y + target.height / 2)
        var description: String? = null
        repeat(30) {
            if (description == null) {
                delay(100)
                automator.waitForIdle()
                description = automator.findOneByTestTag("ciacola-tooltip-description")?.text
            }
        }
        val shortcut = automator.findOneByTestTag("ciacola-tooltip-shortcut")?.text
        crop(evidence, Rectangle(target.x - 220, target.y - 6, 440, 90))
        input.mouseMove(window.x + window.width / 2, window.y + window.height / 2)
        delay(400)
        automator.waitForIdle()
        return description to shortcut
    }

    @Test
    fun undoNamesTheChangeAndErrorsUseTheBanner(): Unit = runSpectreTest(timeout = 240.seconds) {
        val studio = qa.launchStudio(worker = "undo-feedback-508", deckId = "foundation")
        with(studio) {
            for (preset in listOf(DeckThemePreset.StageDark, DeckThemePreset.KeynoteLight)) {
                val theme = if (preset == DeckThemePreset.StageDark) "dark" else "light"
                setThemePreset(preset)

                // An edit, then Undo: no toast on the stage at any time; the tooltips name the change.
                onUi { studioWorkspace.duplicateSlide() }
                settle()
                onUi { studioWorkspace.undo() }
                for (sample in 0 until 8) {
                    delay(150)
                    automator.waitForIdle()
                    assertNull(automator.findOneByTestTag("ciacola-stage-shortcut-toast"), "no toast on the stage after Undo")
                    if (sample == 2) crop("$theme-after-undo-window", null)
                }
                assertNull(automator.findOneByTestTag(StudioNoticeBannerLabels.TEST_TAG), "Undo shows no banner")

                val (redoText, redoShortcut) = hoverTooltip("ciacola-app-bar-redo", "$theme-redo-tooltip")
                println("UNDO_FEEDBACK $theme redo tooltip='$redoText' shortcut='$redoShortcut'")
                assertEquals("Redo Duplicate slide", redoText)
                assertEquals(studioWorkspace.keymap.shortcutText(StudioActions.Redo), redoShortcut)

                onUi { studioWorkspace.duplicateSlide() }
                settle()
                val (undoText, undoShortcut) = hoverTooltip("ciacola-app-bar-undo", "$theme-undo-tooltip")
                println("UNDO_FEEDBACK $theme undo tooltip='$undoText' shortcut='$undoShortcut'")
                assertEquals("Undo Duplicate slide", undoText)
                assertEquals(studioWorkspace.keymap.shortcutText(StudioActions.Undo), undoShortcut)
                onUi { studioWorkspace.undo() }
                settle()

                // Skipping the last slide that plays is refused with a warning under the App Bar.
                val playing = store.document.slides.filter { !it.skipped }
                onUi { playing.dropLast(1).forEach { studioWorkspace.setSlideSkipped(true, it.id) } }
                settle()
                onUi { studioWorkspace.setSlideSkipped(true, playing.last().id) }
                settle()
                delay(1_600)
                automator.waitForIdle()
                assertEquals(LAST_PLAYING_SLIDE_MESSAGE, studioWorkspace.notice?.message)
                val banner = bounds(StudioNoticeBannerLabels.TEST_TAG)
                val appBar = bounds("ciacola-studio-app-bar")
                assertTrue(banner.y >= appBar.y + appBar.height - 1, "the banner sits under the App Bar: $banner vs $appBar")
                crop("$theme-refused-skip-banner", Rectangle(appBar.x, appBar.y, appBar.width, appBar.height + banner.height + 60))
                repeat(playing.size - 1) { onUi { studioWorkspace.undo() } }
                settle()
                assertNull(studioWorkspace.notice, "Undo makes the refusal stale")

                // A deck that does not open: an error banner that stays until it is dismissed.
                onUi { studioWorkspace.showDeckOpenFailed("Broken sample", IOException("the file is not valid JSON")) }
                settle()
                delay(1_600)
                automator.waitForIdle()
                assertEquals(StudioNotice.Kind.Error, studioWorkspace.notice?.kind)
                val errorBanner = bounds(StudioNoticeBannerLabels.TEST_TAG)
                crop("$theme-error-banner", Rectangle(appBar.x, appBar.y, appBar.width, appBar.height + errorBanner.height + 60))
                crop("$theme-error-banner-window", null)
                val close = assertNotNull(automator.findByContentDescription(StudioNoticeBannerLabels.DISMISS_DESCRIPTION).firstOrNull())
                automator.click(close)
                delay(300)
                automator.waitForIdle()
                assertNull(automator.findOneByTestTag(StudioNoticeBannerLabels.TEST_TAG), "the close button removes the banner")
            }
        }
    }
}
