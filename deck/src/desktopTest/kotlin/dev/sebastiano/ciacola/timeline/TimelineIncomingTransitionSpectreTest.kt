package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check that the `Slide` scope draws the element bars of the Magic Move into the slide,
 * not only those of the Magic Move out of it. Slide 2 sits between two Magic Moves: the title moves
 * in and out, the card from slide 1 fades out, and the badge fades in and out.
 */
class TimelineIncomingTransitionSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun text(id: String, value: String, x: Double, y: Double, builds: List<Build> = emptyList()) = NodeSpec(
        id = id,
        frame = FrameSpec(x = x, y = y, w = 700.0, h = 160.0),
        text = TextPayload(RichTextValue.Plain(value), style = "title"),
        builds = builds,
    )

    private val deck = DeckDocument(
        id = "incoming-transition-fixture",
        title = "Incoming transition fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                nodes = listOf(text("title", "Title", 120.0, 120.0), text("card", "Card", 120.0, 700.0)),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
            ),
            SlideSpec(
                id = "s2",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    text("title", "Title", 600.0, 300.0, builds = listOf(Build.Emphasis(beat = 1, effect = "jiggle", durationMs = 500))),
                    text("badge", "Badge", 1000.0, 760.0),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 700),
            ),
            SlideSpec(id = "s3", nodes = listOf(text("title", "Title", 1100.0, 500.0))),
        ),
    )

    private fun QaStudio.transitionRefs(from: String) = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .filter { it.fromSlideId == from }

    private fun QaStudio.bar(trackId: String): AutomatorNode =
        checkNotNull(automator.findOneByTestTag("ciacola-doc-track-bar-$trackId")) { "No bar drawn for $trackId" }

    /** Asserts every bar of [refs] lies between the ruler's x for [startMs] and [endMs] (1 px slack). */
    private fun QaStudio.assertBarsInside(ruler: AutomatorNode, refs: List<DocumentTimelineTrackRef.TransitionTrackBar>, startMs: Int, endMs: Int) {
        val left = rulerPoint(ruler, startMs).x - 1
        val right = rulerPoint(ruler, endMs).x + 1
        for (ref in refs) {
            val bounds = checkNotNull(bar(ref.trackId).boundsOnScreen)
            assertTrue(
                bounds.x >= left && bounds.x + bounds.width <= right,
                "Bar of ${ref.nodeId} (${ref.fromSlideId}->${ref.toSlideId}) at ${bounds.x}..${bounds.x + bounds.width} is inside $left..$right",
            )
        }
    }

    @Test
    fun theSlideScopeDrawsTheMagicMoveIntoTheSlideAndItsBarsCanBeSelected(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            timelineDocked = true,
            timelineExpanded = true,
            worker = "incoming-transition",
            documentFactory = { deck to deckSpecimens {} },
        )
        with(studio) {
            val ruler = openTimeline()
            onUi { controller.setTrackFilter(TimelineTrackFilterMode.CurrentSlide) }
            settle()
            // Slide 2 at Build Step 2/2, as a speaker would look at it.
            restOnBeat(1, 1)
            onUi { controller.fitCurrentScope() }
            settle()
            capture("incoming-transition-01-slide-scope.png")

            val incoming = transitionRefs("s1")
            val outgoing = transitionRefs("s2")
            assertEquals(3, incoming.size, "Move title, exit card and enter badge: $incoming")
            val inBand = checkNotNull(controller.snapshot.transitionHeader("s1", "s2"))
            val outBand = checkNotNull(controller.snapshot.transitionHeader("s2", "s3"))
            assertBarsInside(ruler, incoming, inBand.startMs, inBand.startMs + inBand.segmentMs)
            assertBarsInside(ruler, outgoing, outBand.startMs, outBand.startMs + outBand.segmentMs)

            // The title moves in, jiggles and moves out on one row; the card from slide 1 has its own.
            val rowTags = automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith("ciacola-doc-track-row-") }
            assertEquals(3, rowTags.size, "Rows for the title, the badge and the card: $rowTags")
            val titleRow = checkNotNull(automator.findOneByTestTag(rowTags.first())).boundsOnScreen!!
            val moveIn = incoming.single { it.nodeId == "title" }
            val moveInBar = bar(moveIn.trackId)
            assertTrue(titleRow.contains(moveInBar.centerOnScreen), "The move in is drawn on the title's row")

            // A click on the move in selects it; slide 2 stays the presented slide and keeps its rows.
            awtClick(moveInBar.centerOnScreen)
            settle()
            assertEquals(moveIn.trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
            assertEquals("s2", controller.currentPresentedSlideId)
            assertEquals("title", controller.highlightedNodeId)
            bar(moveIn.trackId)
            capture("incoming-transition-02-move-in-selected.png")

            // The card's fade out is selectable too, and it is not an element on slide 2.
            val cardOut = incoming.single { it.nodeId == "card" }
            awtClick(bar(cardOut.trackId).centerOnScreen)
            settle()
            assertEquals(cardOut.trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
            assertEquals("s2", controller.currentPresentedSlideId)
            capture("incoming-transition-03-card-exit-selected.png")
        }
    }
}
