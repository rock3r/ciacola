package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.TimelineTrackFilterMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * The surfaces of #214 in real windows, in both themes: the Presenter's pre-show check, the Review
 * panel's notice for a discarded comment, and the timeline track list after `Down` moves the
 * selection past the bottom of the list.
 *
 * A keyboard move in the track list scrolls at once, and only as far as it must: the new row ends
 * at the bottom edge of the list, and no frame later shows the list still moving.
 *
 * With `CIACOLA_SPECTRE_CAPTURE_DIR` set, each theme saves the windows.
 */
class JewelBuiltinsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun darkTheme(): Unit = runSpectreTest(timeout = 180.seconds) { surfaces(DeckThemePreset.StageDark, "dark") }

    @Test
    fun lightTheme(): Unit = runSpectreTest(timeout = 180.seconds) { surfaces(DeckThemePreset.KeynoteLight, "light") }

    private suspend fun surfaces(preset: DeckThemePreset, theme: String) {
        val studio = qa.launchStudio(
            preset = preset,
            windowSize = DpSize(1280.dp, 800.dp),
            timelineDocked = true,
            timelineExpanded = true,
            presenterWindowSize = DpSize(1280.dp, 760.dp),
            presenterWindowPosition = WindowPosition(20.dp, 20.dp),
            worker = "jewel-builtins-$theme",
        )
        with(studio) {
            trackListKeyboardMove(theme)

            // The timeline is open, so the Presenter shows its pre-show check.
            val presenter = openPresenterWindow()
            automator.waitForNode(tag = "ciacola-presenter-readiness-banner", timeout = 5.seconds)
            automator.waitForNode(text = "Close Tools", timeout = 5.seconds)
            settle()
            capture("presenter-readiness-$theme.png", targetWindow = presenter)
            closePresenterWindow()

            // A discarded comment shows the notice with its Undo action.
            val panel = openReviewPanel()
            reviewStore.submitComment(placeholderComment(), dispatchImmediate = false)
            automator.waitUntil(description = "the comment is listed", timeout = 5.seconds) { reviewStore.comments.isNotEmpty() }
            onUi { reviewStore.deleteComment(COMMENT_ID) }
            automator.waitUntil(description = "the comment is discarded", timeout = 5.seconds) { reviewStore.comments.isEmpty() }
            settle()
            automator.waitForNode(tag = "ciacola-review-trash-restore-banner", timeout = 5.seconds)
            automator.waitForNode(text = "Undo", timeout = 5.seconds)
            settle()
            capture("review-discarded-notice-$theme.png", targetWindow = panel)
        }
    }

    /** Clicks the first track row, then presses `Down` until the selection is past the list's bottom edge. */
    private suspend fun QaStudio.trackListKeyboardMove(theme: String) {
        openTimeline()
        onUi { controller.setTrackFilter(TimelineTrackFilterMode.AllSlides) }
        settle()
        val list = automator.waitForNode(tag = TRACKS, timeout = 5.seconds)
        val listBounds = checkNotNull(list.boundsOnScreen)
        val rows = rowTags()
        assertTrue(rows.isNotEmpty(), "the sample deck has track rows")
        automator.click(checkNotNull(automator.findOneByTestTag(rows.first())))
        settle()
        capture("timeline-before-keys-$theme.png")

        // The rows the list shows in full before any key: a press stops once the selection leaves them.
        val shownInFull = rows.filter { tag ->
            val b = automator.findOneByTestTag(tag)?.boundsOnScreen ?: return@filter false
            b.y >= listBounds.y && b.y + b.height <= listBounds.y + listBounds.height
        }.toSet()
        var presses = 0
        // Under Gradle no window has the OS keyboard focus. After the click, the timeline panel holds the
        // keyboard as a fallback focus target, which publishes no `Focused` semantics, so Spectre's own key
        // press finds no recipient. `input` sends the key to the window's canvas, as macOS does for the key
        // window, and Compose routes it to the element that holds the keyboard.
        while (presses < MAX_PRESSES) {
            input.tap(KeyEvent.VK_DOWN)
            presses++
            automator.waitForIdle()
            val selected = selectedRowTag()
            if (selected != null && selected !in shownInFull) break
        }
        settle()
        val selected = checkNotNull(selectedRowTag()) { "a row is selected" }
        val rowBounds = checkNotNull(automator.findOneByTestTag(selected)?.boundsOnScreen)
        println(
            "JEWEL_BUILTINS $theme presses=$presses list=${listBounds.y}..${listBounds.y + listBounds.height} " +
                "row=${rowBounds.y}..${rowBounds.y + rowBounds.height}",
        )
        val listBottom = listBounds.y + listBounds.height
        assertTrue(
            kotlin.math.abs(rowBounds.y + rowBounds.height - listBottom) <= 1,
            "the row Down moved to ends at the list's bottom edge ($rowBounds, list ends at $listBottom)",
        )
        capture("timeline-after-keys-$theme.png")
    }

    private fun QaStudio.rowTags(): List<String> =
        automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith(ROW_PREFIX) }

    private fun QaStudio.selectedRowTag(): String? {
        val trackId = when (val sel = controller.selection) {
            is dev.sebastiano.ciacola.timeline.DocumentTimelineSelection.Track -> sel.trackId
            is dev.sebastiano.ciacola.timeline.DocumentTimelineSelection.Loop -> "doc:loop:${sel.loopId}"
            else -> return null
        }
        return rowTags().firstOrNull { it == "$ROW_PREFIX$trackId" }
    }

    private fun placeholderComment() = SlideReviewComment(
        id = COMMENT_ID,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "Placeholder slide",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = "Placeholder"),
        note = "Placeholder note",
        createdAt = Instant.now().toString(),
    )

    private companion object {
        const val TRACKS = "ciacola-doc-timeline-track-list"
        const val ROW_PREFIX = "ciacola-doc-track-row-"
        const val COMMENT_ID = "rc-jewel-builtins"
        const val MAX_PRESSES = 40
    }
}
