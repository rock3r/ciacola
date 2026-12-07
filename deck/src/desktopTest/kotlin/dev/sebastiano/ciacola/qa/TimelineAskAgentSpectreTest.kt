package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.InputEvent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * "Ask Agent…" on a timeline animation bar opens the review composer next to that bar, and the
 * comment it sends names the exact build in the deck file.
 */
class TimelineAskAgentSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun rightClickingABuildBarAsksTheAgentAboutThatBuild(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(worker = "timeline-ask-agent")
        with(studio) {
            val ruler = openTimeline()
            // The first animation bar on the first slide: its row, its bar and its build.
            val refs = controller.snapshot.trackRefsByTrackId
            val row = controller.snapshot.snapshot.tracks.first { r ->
                (refs[r.trackId] as? DocumentTimelineTrackRef.SlideBuildTrack)?.sceneIndex == 0
            }
            val ref = refs.getValue(row.trackId) as DocumentTimelineTrackRef.SlideBuildTrack
            val bar = row.blocks.first { it.trackId == row.trackId }
            restOnBeat(sceneIndex = 0, frameIndex = ref.beatIndex)
            openTimeline()

            val rowTag = "ciacola-doc-track-row-${row.trackId}"
            val rowNode = automator.findOneByTestTag(rowTag) ?: error(
                "no $rowTag; rows shown: " +
                    automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith("ciacola-doc-track-row-") },
            )
            val barPoint = Point(rulerPoint(ruler, bar.startMs + bar.durationMs / 2).x, rowNode.center().y)
            awtClick(barPoint, buttonMask = InputEvent.BUTTON3_DOWN_MASK)
            settle()
            // Menu rows carry no test tag here; the row is found by its label.
            val askItem = automator.allNodes().lastOrNull { it.text == "Ask Agent…" || "Ask Agent…" in it.texts }
                ?: error("no Ask Agent item at $barPoint; texts: " + automator.allNodes().mapNotNull { it.text }.take(80))
            settle()
            saveScreenshot("timeline-ask-agent-1-menu.png")

            automator.click(askItem)
            automator.waitUntil(description = "the composer opens about the build", timeout = 5.seconds) {
                review.pendingSelection?.animation != null
            }
            val composer = automator.waitForNode(tag = "ciacola-review-composer-popup", timeout = 5.seconds)
            settle()
            saveScreenshot("timeline-ask-agent-2-composer.png")

            // Next to the bar: just above or below the row, overlapping the bar horizontally.
            val composerBounds = checkNotNull(composer.boundsOnScreen)
            val rowBounds = checkNotNull(rowNode.boundsOnScreen)
            val gapAbove = rowBounds.y - (composerBounds.y + composerBounds.height)
            val gapBelow = composerBounds.y - (rowBounds.y + rowBounds.height)
            val p = review.pendingSelection
            assertTrue(
                gapAbove in 0..40 || gapBelow in 0..40,
                "composer $composerBounds is not next to row $rowBounds; anchor=${p?.anchorBoundsInRoot} " +
                    "token=${p?.anchorWindowToken?.let { it.javaClass.name + "@" + System.identityHashCode(it) }}",
            )
            assertTrue(
                barPoint.x in (composerBounds.x - 400)..(composerBounds.x + composerBounds.width + 400),
                "composer $composerBounds is far from the bar at $barPoint",
            )

            automator.click(automator.waitForNode(tag = "ciacola-review-note-input", timeout = 5.seconds))
            automator.typeText("Make this entrance slower")
            automator.waitUntil(description = "note typed", timeout = 5.seconds) {
                automator.findOneByTestTag("ciacola-review-note-input")?.editableText?.contains("slower") == true
            }
            automator.click(automator.waitForNode(tag = "ciacola-review-queue-button", timeout = 5.seconds))
            automator.waitUntil(description = "the comment is queued", timeout = 10.seconds) {
                reviewStore.comments.any { it.animation != null }
            }

            val comment = reviewStore.comments.single { it.animation != null }
            val animation = assertNotNull(comment.animation)
            assertEquals(ReviewAnimationKind.Build, animation.kind)
            assertEquals(ref.slideId, animation.slideId)
            assertEquals(ref.nodeId, animation.nodeId)
            assertEquals(ref.buildIndex, animation.buildIndex)
            assertEquals(0, comment.sceneIndex)
            assertEquals(ref.beatIndex, comment.frameIndex)
            assertEquals(ref.slideId, comment.slideId)
            assertEquals(ref.nodeId, comment.nodeId)
            assertTrue(animation.summary.isNotBlank())
            // The stage rests on the build's Build Step with the element showing: a screenshot of
            // that moment, and a pin on the element.
            val shot = assertNotNull(comment.screenshotPath, "a screenshot of the build's Build Step")
            assertTrue(File(shot).length() > 0L)
            assertNotNull(comment.selectionBounds)

            val prompt = reviewStore.formatAgentMessage(listOf(comment))
            assertTrue(animation.deckPath in prompt, prompt)
            settle()
            saveScreenshot("timeline-ask-agent-3-after-queue.png")
            val panel = openReviewPanel()
            saveScreenshot("timeline-ask-agent-4-review-feed.png", targetWindow = panel)
        }
    }
}
