package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The Overview grid in a real Studio window: a card dragged with the pointer moves its slide, the
 * thumbnails show the slides at their new places, and an edit shows up in its own thumbnail.
 */
class OverviewThumbnailsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aDraggedCardMovesItsSlideAndTheThumbnailsFollow(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(deckId = "foundation", windowSize = DpSize(1360.dp, 900.dp), worker = "overview-thumbnails")
        with(studio) {
            restOnBeat(0, 0)
            fun ids() = store.document.slides.filterNot { it.skipped }.map { it.id }
            automator.click(automator.waitForNode(tag = "ciacola-app-bar-overview", timeout = 5.seconds))
            automator.waitForNode(tag = "easel-overview-grid-toggle", timeout = 6.seconds)
            settle()
            waitForWindowVisualIdle()
            automator.click(automator.waitForNode(tag = "easel-overview-grid-toggle", timeout = 5.seconds))
            automator.waitForNode(tag = "easel-overview-grid-card-0", timeout = 5.seconds)
            settle()
            waitForWindowVisualIdle()
            val first = checkNotNull(automator.findOneByTestTag("easel-overview-grid-card-0")?.boundsOnScreen)
            val before = ids()
            println("OVERVIEW slides=$before ${saveScreenshot("overview-1-before.png")}")

            val target = checkNotNull(automator.findOneByTestTag("easel-overview-grid-card-2")?.boundsOnScreen)
            val input = inputFor(window)
            val x = first.x + first.width / 2
            val y = first.y + first.height / 2
            val dx = target.x + target.width / 2 - x
            val dy = target.y + target.height / 2 - y
            input.mouseMove(x, y)
            delay(60)
            input.mousePress()
            for (i in 1..12) {
                input.mouseMove(x + dx * i / 12, y + dy * i / 12)
                delay(25)
            }
            println("OVERVIEW ${saveScreenshot("overview-2-dragging.png")}")
            input.mouseRelease()
            settle()
            waitForWindowVisualIdle()
            println("OVERVIEW slides=${ids()} ${saveScreenshot("overview-3-moved.png")}")
            assertEquals(before[0], ids()[2], "the dragged slide is third")

            onUi {
                store.edit("Background") { d ->
                    d.copy(slides = d.slides.map { if (it.id == before[0]) it.copy(background = Fill.Solid("#B3261E")) else it })
                }
            }
            settle()
            waitForWindowVisualIdle()
            println("OVERVIEW ${saveScreenshot("overview-4-edited.png")}")

            onUi { store.edit("Delete") { DeckSlideEdits.deleteSlide(it, before[1]).first } }
            settle()
            waitForWindowVisualIdle()
            println("OVERVIEW slides=${ids()} ${saveScreenshot("overview-5-deleted.png")}")

            automator.click(automator.waitForNode(tag = "easel-overview-grid-card-1", timeout = 5.seconds))
            settle()
            waitForWindowVisualIdle()
            println("OVERVIEW ${saveScreenshot("overview-6-opened.png")}")
            assertEquals(1, animatic.targetIndex.sceneIndex, "a click opens the slide at its new place")
        }
    }
}
