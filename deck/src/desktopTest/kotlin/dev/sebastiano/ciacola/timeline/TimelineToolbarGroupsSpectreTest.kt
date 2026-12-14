package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Drives the grouped timeline toolbar (#156) in a real Studio window: the playback toggle buttons,
 * the This Slide | All Slides segmented control and the Fit split button. It also captures the
 * toolbar and the Animate pane in both themes.
 */
class TimelineToolbarGroupsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun captureInDarkTheme(): Unit = runSpectreTest(timeout = 180.seconds) { capture(DeckThemePreset.StageDark) }

    @Test
    fun captureInLightTheme(): Unit = runSpectreTest(timeout = 180.seconds) { capture(DeckThemePreset.KeynoteLight) }

    private suspend fun capture(preset: DeckThemePreset) {
        val theme = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark"
        with(qa.launchStudio(preset = preset, worker = "timeline-toolbar-156")) {
            openTimeline()
            onUi {
                controller.playCurrentSlideOnly = false
                controller.previewLoopsLive = false
            }
            settle()

            // The scope segments switch the track filter with a real click.
            clickTag("ciacola-timeline-filter-current")
            assertEquals(TimelineTrackFilterMode.CurrentSlide, controller.trackFilterMode)
            clickTag("ciacola-timeline-filter-all")
            assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)

            // The playback toggles are toggle buttons: a click flips the controller flag.
            clickTag("ciacola-timeline-this-slide-only")
            assertTrue(controller.playCurrentSlideOnly)
            clickTag("ciacola-timeline-preview-loops")
            assertTrue(controller.previewLoopsLive)

            selectFirstBuild()
            saveScreenshot("toolbar-$theme-toggles-on.png")

            clickTag("ciacola-timeline-this-slide-only")
            clickTag("ciacola-timeline-preview-loops")
            assertFalse(controller.playCurrentSlideOnly)
            assertFalse(controller.previewLoopsLive)
            saveScreenshot("toolbar-$theme-toggles-off.png")

            // Fit is a split button: a click fits the scope, and Down on it opens the menu with both fits.
            clickTag("ciacola-doc-timeline-fit-all")
            automator.pressKey(KeyEvent.VK_DOWN)
            settle()
            saveScreenshot("toolbar-$theme-fit-menu.png")
            automator.waitForNode(text = "Fit Slide", timeout = 5.seconds)
            automator.click(automator.waitForNode(text = "Fit Deck", timeout = 5.seconds))
            settle()
            assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
        }
    }

    private suspend fun QaStudio.clickTag(tag: String) {
        automator.click(automator.waitForNode(tag = tag, timeout = 10.seconds))
        settle()
    }

    private suspend fun QaStudio.selectFirstBuild() {
        val build = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first()
        onUi {
            studioWorkspace.activeTab = StudioInspectorTab.Animate
            controller.selectTrack(build.trackId)
        }
        settle()
    }
}
