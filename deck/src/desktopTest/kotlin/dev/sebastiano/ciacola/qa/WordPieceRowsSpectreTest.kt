package dev.sebastiano.ciacola.qa

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Slot
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.testing.runSpectreTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import org.junit.Rule

/**
 * A word-delivery build whose words carry punctuation, in a real Studio window. The timeline shows
 * one row per word, with the punctuation inside the word (`…we`, `(a)`, `word,`), and each row
 * drives only its own glyphs on stage.
 *
 * For each row in turn the test selects it, lets only that row play first (every other row waits
 * 1 s) and parks the playhead in that gap, so the stage shows the selected row's glyphs alone.
 * Each screenshot path is printed as `WORD_PIECE_ROWS_EVIDENCE`, and so is a clip of all rows.
 */
class WordPieceRowsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private val words = listOf("…we", "(a)", "word,", "—", "end")

    private fun fixture(): DeckDocument = DeckDocument(
        id = "word-piece-rows-fixture",
        title = "Word Piece Rows Fixture",
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Words",
                background = Fill.Solid("#111827"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "line",
                        frame = FrameSpec(x = 160.0, y = 420.0, w = 1600.0, h = 200.0),
                        text = TextPayload(value = RichTextValue.Plain(words.joinToString(" ")), size = 96.0),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, by = DeliveryBy.Word)),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun eachWordRowDrivesOnlyItsOwnGlyphs(): Unit = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(
            worker = "word-piece-rows",
            windowSize = DpSize(1360.dp, 1000.dp),
            documentFactory = { fixture() to deckSpecimens { } },
        )
        with(studio) {
            openTimeline()
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val ref = onUi {
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "line" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
                track
            }
            settle()

            val rows = controller.fragmentSlotsFor(ref).filter { it.address != Slot.SIZE_ADDRESS }.map { it.address }
            println("WORD_PIECE_ROWS rows=$rows")
            assertEquals(words.map { "$it#0" }, rows, "one timeline row per word, punctuation inside the word")
            // The timeline lists the rows that carry a manual delay: give every row one.
            onUi { for (address in rows) controller.setFragmentManualDelay(ref, address, 0) }
            settle()
            for (address in rows) {
                automator.waitForNode(tag = "ciacola-timeline-fragment-subrow-$address", timeout = 5.seconds)
            }
            val summary = automator.findOneByTestTag("ciacola-fragment-summary")?.text
            println("WORD_PIECE_ROWS summary=$summary")

            suspend fun showOnly(address: String) {
                onUi {
                    for (other in rows) controller.setFragmentManualDelay(ref, other, if (other == address) 0 else 1000)
                    controller.selectedFragmentAddress = address
                }
                settle()
                val bar = controller.snapshot.snapshot.tracks.flatMap { it.blocks }.first { it.trackId == ref.trackId }
                onUi { controller.seekToMs(bar.startMs + 600, isTimelineScrub = true) }
                settle()
                waitForWindowVisualIdle()
            }

            for ((index, address) in rows.withIndex()) {
                showOnly(address)
                val file = saveScreenshot("word-row-${index + 1}")
                println("WORD_PIECE_ROWS_EVIDENCE ${file.absolutePath}")
            }

            val clip = record("word-rows-cycle", fps = 10) {
                for (address in rows) {
                    showOnly(address)
                    kotlinx.coroutines.delay(900)
                }
            }
            println("WORD_PIECE_ROWS_EVIDENCE ${clip.mp4.absolutePath}")
            println("WORD_PIECE_ROWS_EVIDENCE ${clip.gif.absolutePath}")
        }
    }
}
