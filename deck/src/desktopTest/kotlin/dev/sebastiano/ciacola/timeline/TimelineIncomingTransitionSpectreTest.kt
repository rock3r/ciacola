package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TrackKind
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.ciacola.qa.findSkiaLayer
import dev.sebastiano.ciacola.qa.runOnEdt
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * Real-window check that the `Slide` scope draws the element bars of the Magic Move into the slide,
 * not only those of the Magic Move out of it. Slide 2 sits between two Magic Moves: the title moves
 * in and out, the card from slide 1 fades out, and the badge fades in and out. The test reads the
 * bars from the window's pixels and clicks them with real pointer events.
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

    private fun QaStudio.transition(from: String, nodeId: String) = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.fromSlideId == from && it.nodeId == nodeId }

    private fun QaStudio.block(trackId: String): TimelineBlockBar =
        controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == trackId }

    private fun QaStudio.row(trackId: String): AutomatorNode =
        checkNotNull(automator.findOneByTestTag("ciacola-doc-track-row-$trackId")) { "No row ciacola-doc-track-row-$trackId" }

    /** Screen point in the middle of [trackId]'s bar, on the row [rowTrackId]. */
    private fun QaStudio.barCentre(ruler: AutomatorNode, rowTrackId: String, trackId: String): Point {
        val b = block(trackId)
        val bounds = checkNotNull(row(rowTrackId).boundsOnScreen)
        return Point(rulerPoint(ruler, b.startMs + b.durationMs / 2).x, bounds.y + bounds.height / 2)
    }

    /** The colour of the window at the screen point [p]. */
    private suspend fun QaStudio.colourAt(image: BufferedImage, p: Point): Int {
        val (origin, layerWidth) = runOnEdt { checkNotNull(findSkiaLayer(window)).let { it.locationOnScreen to it.width } }
        val scale = image.width.toDouble() / layerWidth
        val x = ((p.x - origin.x) * scale).roundToInt().coerceIn(0, image.width - 1)
        val y = ((p.y - origin.y) * scale).roundToInt().coerceIn(0, image.height - 1)
        return image.getRGB(x, y)
    }

    private fun close(rgb: Int, target: Int): Boolean =
        (0..2).all { s -> abs(((rgb shr (s * 8)) and 0xFF) - ((target shr (s * 8)) and 0xFF)) < 48 }

    /** The lane's bar colours: green for a Magic Move, blue for an entrance, exit or emphasis. */
    private fun barColour(ref: DocumentTimelineTrackRef.TransitionTrackBar): Int =
        if (ref.trackPlan.kind == TrackKind.TransitionMove) 0xFF66C285.toInt() else 0xFF7B93DB.toInt()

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

            val jiggle = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.slideId == "s2" && it.nodeId == "title" }
                .trackId
            val titleIn = transition("s1", "title")
            val cardOut = transition("s1", "card")
            val badgeIn = transition("s1", "badge")
            val titleOut = transition("s2", "title")
            val badgeOut = transition("s2", "badge")

            // One row per element: the title (row of its own Emphasis), the badge (row of its exit
            // in the transition out), then the card, which only leaves slide 1.
            val rowTags = automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith("ciacola-doc-track-row-") }
            assertEquals(
                listOf(jiggle, badgeOut.trackId, cardOut.trackId).map { "ciacola-doc-track-row-$it" },
                rowTags,
            )

            // Every bar is drawn in its row: the transition in, the Emphasis and the transition out.
            val image = screenshot()
            val inBand = checkNotNull(controller.snapshot.transitionHeader("s1", "s2"))
            val bars = listOf(
                Triple(jiggle, titleIn, true), Triple(jiggle, titleOut, false),
                Triple(badgeOut.trackId, badgeIn, true), Triple(badgeOut.trackId, badgeOut, false),
                Triple(cardOut.trackId, cardOut, true),
            )
            for ((rowId, ref, incoming) in bars) {
                val b = block(ref.trackId)
                if (incoming) {
                    assertTrue(b.startMs >= inBand.startMs && b.startMs + b.durationMs <= inBand.startMs + inBand.segmentMs)
                }
                val rgb = colourAt(image, barCentre(ruler, rowId, ref.trackId))
                assertTrue(
                    close(rgb, barColour(ref)),
                    "The bar of ${ref.nodeId} (${ref.fromSlideId}->${ref.toSlideId}) is drawn: #${Integer.toHexString(rgb)}",
                )
            }

            // A click on the move in selects it; slide 2 stays the presented slide and keeps its rows.
            awtClick(barCentre(ruler, jiggle, titleIn.trackId))
            settle()
            assertEquals(titleIn.trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
            assertEquals("s2", controller.currentPresentedSlideId)
            assertEquals("title", controller.highlightedNodeId)
            row(jiggle)
            capture("incoming-transition-02-move-in-selected.png")

            // The card's fade out is selectable too, though the card is not on slide 2.
            awtClick(barCentre(ruler, cardOut.trackId, cardOut.trackId))
            settle()
            assertEquals(cardOut.trackId, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
            assertEquals("s2", controller.currentPresentedSlideId)
            capture("incoming-transition-03-card-exit-selected.png")
        }
    }
}
