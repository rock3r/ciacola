package dev.sebastiano.ciacola.timeline

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.qa.QaStudio
import dev.sebastiano.ciacola.qa.QaStudioRule
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * Real-window check of the per-element timeline rows: a slide with a text Change (like a talk slide
 * that rewrites one sentence) and a Magic Move to the next slide. The title's Change and its Magic
 * Move share one row, with the Exit, Move and Enter bars inside it. Stepping, scrubbing, clicking
 * and dragging all run through real pointer and key events.
 */
class TimelineElementRowsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val deck = DeckDocument(
        id = "element-rows-fixture",
        title = "Element rows fixture",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 120.0, y = 200.0, w = 1400.0, h = 160.0),
                        text = TextPayload(RichTextValue.Plain("It is just alpha"), style = "title"),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "It is not alpha") }) },
                                durationMs = 600,
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "card",
                        frame = FrameSpec(x = 120.0, y = 600.0, w = 600.0, h = 200.0),
                        text = TextPayload(RichTextValue.Plain("Card")),
                        builds = listOf(Build.Enter(beat = 1, effect = "fade", durationMs = 300)),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
            ),
            SlideSpec(
                id = "s2",
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 120.0, y = 200.0, w = 1400.0, h = 160.0),
                        text = TextPayload(RichTextValue.Plain("It is a whole pipeline"), style = "title"),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.changeTrackId(): String = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == "title" && it.isTextMorph }
        .trackId

    private fun QaStudio.moveTrackId(): String = controller.snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
        .single { it.nodeId == "title" }
        .trackId

    private fun QaStudio.titleChange(): Build.Change =
        store.document.slides[0].nodes.first { it.id == "title" }.builds.single() as Build.Change

    /**
     * Presses [keyCode] and waits for the deck to step to [expected].
     *
     * Under Gradle the test app is never the active app, so no window has the OS keyboard focus. After a
     * click in the timeline, the timeline panel holds the keyboard as a fallback focus target, which
     * publishes no `Focused` semantics. Spectre's own key press then finds no recipient. `input` sends
     * the key to the Story window's canvas, as macOS does for the key window, and Compose routes it to
     * the element that holds the keyboard.
     */
    private suspend fun QaStudio.step(keyCode: Int, expected: Storyboard.Index) {
        input.tap(keyCode)
        automator.waitUntil(description = "step to $expected (at ${animatic.presentedIndex})", timeout = 5.seconds) {
            animatic.presentedIndex == expected
        }
        settle()
    }

    private fun QaStudio.block(trackId: String): TimelineBlockBar =
        controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == trackId }

    /** Screen point inside the row at [timeMs]; [yDp] is measured from the row's top edge. */
    private fun QaStudio.pointInRow(ruler: AutomatorNode, row: AutomatorNode, timeMs: Int, yDp: Int): Point =
        Point(rulerPoint(ruler, timeMs).x, checkNotNull(row.boundsOnScreen).y + yDp)

    /** Middle of a phase bar of the Change, on the master timeline. */
    private fun QaStudio.phaseMidMs(change: String, phase: SlotPhase): Int {
        val timings = controller.resolvedTextMorphPhases(controller.snapshot.trackRefsByTrackId.getValue(change))
        val timing = when (phase) {
            SlotPhase.Exit -> timings.exit
            SlotPhase.Move -> timings.move
            SlotPhase.Enter -> timings.enter
        }
        return block(change).startMs + (timing.delayMs ?: 0) + (timing.durationMs ?: 500) / 2
    }

    @Test
    fun changeAndMagicMoveShareARowAndThePhaseBarsCanBeSteppedScrubbedAndDragged(): Unit =
        runSpectreTest(timeout = 180.seconds) {
            val studio = qa.launchStudio(
                timelineDocked = true,
                timelineExpanded = true,
                worker = "element-rows",
                documentFactory = { deck to deckSpecimens {} },
            )
            with(studio) {
                val ruler = openTimeline()
                val change = changeTrackId()
                val move = moveTrackId()

                // One row for the title and one for the card. The Magic Move has no row of its own.
                val rowTags = automator.allNodes().mapNotNull { it.testTag }.filter { it.startsWith("ciacola-doc-track-row-") }
                assertEquals(listOf("ciacola-doc-track-row-$change", "ciacola-doc-track-row-doc:s1:b1:card:0"), rowTags)
                val titleRow = checkNotNull(automator.findOneByTestTag("ciacola-doc-track-row-$change"))
                val cardRow = checkNotNull(automator.findOneByTestTag("ciacola-doc-track-row-doc:s1:b1:card:0"))
                // The title's row is taller: it holds the Exit, Move and Enter bars under the Change bar.
                // Measure in dp from the window bounds: screen bounds round the top down and the bottom
                // up, so a row that starts on an odd pixel of a 2x display reads one point taller.
                fun heightDp(row: AutomatorNode): Double = row.boundsInWindow.height / pixelScale()
                assertEquals(56.0, heightDp(titleRow), 0.01, "Title row height")
                assertTrue(heightDp(cardRow) < 56.0, "Card row has no phase bars")
                assertNull(
                    automator.findOneByTestTag("ciacola-timeline-expanded-text-$change"),
                    "No word rows until a word is placed by hand",
                )
                capture("element-rows-01-rows.png")

                // Step forward through the Change and the Magic Move, then back. A click gives the window
                // keyboard focus first, as a speaker's first click would.
                automator.click(cardRow)
                settle()
                step(KeyEvent.VK_PAGE_DOWN, Storyboard.Index(0, 1))
                capture("element-rows-02-after-change.png")
                step(KeyEvent.VK_PAGE_DOWN, Storyboard.Index(1, 0))
                capture("element-rows-03-after-magic-move.png")
                step(KeyEvent.VK_PAGE_UP, Storyboard.Index(0, 1))
                step(KeyEvent.VK_PAGE_UP, Storyboard.Index(0, 0))
                capture("element-rows-04-back-to-start.png")

                // Scrub with the mouse into the Magic Move, then back into the Change.
                val changeBlock = block(change)
                val moveBlock = block(move)
                val y = rulerPoint(ruler, 0).y
                automator.swipe(
                    startX = rulerPoint(ruler, 40).x,
                    startY = y,
                    endX = rulerPoint(ruler, moveBlock.startMs + moveBlock.durationMs / 2).x,
                    endY = y,
                    steps = 24,
                    duration = 480.milliseconds,
                )
                settle()
                assertTrue(
                    controller.playheadMs in moveBlock.startMs..(moveBlock.startMs + moveBlock.durationMs),
                    "Scrubbed into the Magic Move (${controller.playheadMs} ms)",
                )
                capture("element-rows-05-scrub-in-magic-move.png")
                automator.swipe(
                    startX = rulerPoint(ruler, moveBlock.startMs + moveBlock.durationMs / 2).x,
                    startY = y,
                    endX = rulerPoint(ruler, changeBlock.startMs + changeBlock.durationMs / 2).x,
                    endY = y,
                    steps = 24,
                    duration = 480.milliseconds,
                )
                settle()
                assertTrue(
                    controller.playheadMs in changeBlock.startMs..(changeBlock.startMs + changeBlock.durationMs),
                    "Scrubbed back into the Change (${controller.playheadMs} ms)",
                )
                capture("element-rows-06-scrub-back-in-change.png")

                // Bars sit 14 dp tall at the top of the row; the three phase lanes follow, 10 dp each, 1 dp apart.
                fun laneY(index: Int) = 16 + index * 11 + 5

                // A click on the Exit bar selects the Change and its Exit phase.
                awtClick(pointInRow(ruler, titleRow, phaseMidMs(change, SlotPhase.Exit), laneY(0)))
                settle()
                assertEquals(change, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
                assertEquals(change to SlotPhase.Exit, controller.selectedMorphPhase)
                capture("element-rows-07-exit-selected.png")

                // A click on the Magic Move bar in the same row selects the move, not the row's first bar.
                awtClick(pointInRow(ruler, titleRow, moveBlock.startMs + moveBlock.durationMs / 2, 7))
                settle()
                assertEquals(move, (controller.selection as? DocumentTimelineSelection.Track)?.trackId)
                assertNull(controller.selectedMorphPhase?.takeIf { it.first == change }, "No phase of the Change stays selected")

                // Dragging the Move bar writes only `phases.move.delayMs`.
                val from = pointInRow(ruler, titleRow, phaseMidMs(change, SlotPhase.Move), laneY(1))
                awtDrag(from = from, to = Point(from.x + 40, from.y), steps = 12)
                settle()
                val phases = assertNotNull(titleChange().morph?.phases, "The drag wrote the phases")
                val movePhase = assertNotNull(phases.move)
                assertTrue((movePhase.delayMs ?: 0) > 0, "Move starts later (${movePhase.delayMs} ms)")
                assertNull(movePhase.durationMs, "Moving a phase does not pin its length")
                assertNull(phases.exit)
                assertNull(phases.enter)
                assertEquals(change to SlotPhase.Move, controller.selectedMorphPhase)
                assertTrue(!store.hasOpenTransaction, "The drag commits its edit")
                capture("element-rows-08-move-dragged.png")

                // The edited slide still steps forward and back.
                restOnBeat(0, 0)
                step(KeyEvent.VK_PAGE_DOWN, Storyboard.Index(0, 1))
                step(KeyEvent.VK_PAGE_DOWN, Storyboard.Index(1, 0))
                step(KeyEvent.VK_PAGE_UP, Storyboard.Index(0, 1))
                capture("element-rows-09-stepped-after-edit.png")
            }
        }
}
