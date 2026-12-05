package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoopConfigSpec
import dev.sebastiano.ciacola.document.LoopStartAnchor
import dev.sebastiano.ciacola.document.LoopStartSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import org.jetbrains.jewel.foundation.theme.JewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `loopConfigs[loopId].start` moves a loop's Timeline bar, and so its clock origin in Studio and in
 * capture export, to its anchor plus its delay.
 */
@OptIn(ExperimentalTestApi::class)
class LoopStartTest {

    // In the fixture, "demo.pulse/ambient" is a shared loop on s001 and s003 (two beats), and
    // s002 -> s003 is a 400 ms Dissolve. The slide-local "wave" loop lives on s002.
    private val pulseLoopId = "demo.pulse/ambient"

    private fun pulse(doc: DeckDocument): Pair<DocumentTimelineSnapshot, TimelineTrackRow> {
        val snapshot = TimelineFixtures.controller(doc).snapshot
        return snapshot to snapshot.snapshot.tracks.single { it.trackId == "doc:loop:$pulseLoopId" }
    }

    private fun withStart(start: LoopStartSpec?): DeckDocument = TimelineFixtures.deck().copy(
        loopConfigs = if (start != null) mapOf(pulseLoopId to LoopConfigSpec(start = start)) else emptyMap(),
    )

    private fun DocumentTimelineSnapshot.s003Bar(row: TimelineTrackRow) = row.blocks.single { it.sceneIndex == 2 }

    @Test
    fun `without a start the loop bar starts with the incoming transition`() {
        val (snapshot, row) = pulse(TimelineFixtures.deck())
        val transition = snapshot.transitionHeader("s002", "s003")!!
        assertEquals(400, transition.segmentMs)
        assertEquals(transition.startMs, snapshot.s003Bar(row).startMs)
    }

    @Test
    fun `the loop bar starts at its anchor plus its delay`() {
        // Expected start from the same snapshot: a later start can lengthen a slide hold so the loop
        // still plays one full period, which moves later slides.
        val cases: List<Pair<LoopStartSpec, (DocumentTimelineSnapshot) -> Int>> = listOf(
            LoopStartSpec(after = LoopStartAnchor.Slide, delayMs = 100L) to { s -> s.transitionHeader("s002", "s003")!!.startMs + 100 },
            LoopStartSpec(after = LoopStartAnchor.TransitionEnd) to { s -> s.transitionEnd() },
            LoopStartSpec(after = LoopStartAnchor.TransitionEnd, delayMs = 250L) to { s -> s.transitionEnd() + 250 },
            LoopStartSpec(after = LoopStartAnchor.Beat, beat = 0) to { s -> s.beatHeader("s003", 0)!!.startMs },
            LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1, delayMs = 50L) to { s -> s.beatHeader("s003", 1)!!.startMs + 50 },
            // A beat past the slide's last one means its last.
            LoopStartSpec(after = LoopStartAnchor.Beat, beat = 9) to { s -> s.beatHeader("s003", 1)!!.startMs },
        )
        for ((start, expected) in cases) {
            val (snapshot, row) = pulse(withStart(start))
            val bar = snapshot.s003Bar(row)
            assertEquals(expected(snapshot), bar.startMs, "Bar start for $start")
            val slideEndMs = snapshot.snapshot.slides.single { it.sceneIndex == 2 }.endMs
            assertEquals(slideEndMs, bar.startMs + bar.durationMs, "The bar still ends with its slide for $start")
            assertTrue(bar.durationMs >= 4_000, "The slide holds long enough for one loop period for $start")
            val ref = snapshot.trackRefsByTrackId["doc:loop:$pulseLoopId"] as DocumentTimelineTrackRef.LoopTrackBar
            assertEquals(start, ref.start)
        }
    }

    private fun DocumentTimelineSnapshot.transitionEnd(): Int =
        transitionHeader("s002", "s003")!!.let { it.startMs + it.segmentMs }

    private fun loopDeck(slideCount: Int, periodMs: Long, start: LoopStartSpec): DeckDocument = DeckDocument(
        id = "loop-start-hold",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        loopPeriodsMs = mapOf(pulseLoopId to periodMs),
        loopConfigs = mapOf(pulseLoopId to LoopConfigSpec(start = start)),
        slides = List(slideCount) { i ->
            SlideSpec(
                id = "h$i",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "h$i:pulse",
                        frame = FrameSpec(x = 100.0, y = 100.0, w = 400.0, h = 300.0),
                        specimen = SpecimenPayload(ref = "demo.pulse"),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.None),
            )
        },
    )

    @Test
    fun `a start delay past the slide end holds the slide for the wait plus one period`() {
        for (delayMs in listOf(2_000L, 10_000L)) {
            val (snapshot, row) = pulse(loopDeck(slideCount = 1, periodMs = 4_000L, start = LoopStartSpec(delayMs = delayMs)))
            val slide = snapshot.snapshot.slides.single()
            val bar = row.blocks.single()
            assertEquals(slide.startMs + delayMs.toInt(), bar.startMs, "The bar starts after the full $delayMs ms delay")
            assertEquals(bar.startMs + 4_000, slide.endMs, "The slide holds for the delay plus one period ($delayMs ms)")
            assertEquals(slide.endMs, bar.startMs + bar.durationMs)
        }
    }

    @Test
    fun `the bar waits the same longest delay as the player`() {
        for (delayMs in listOf(LoopStartSpec.MAX_DELAY_MS, LoopStartSpec.MAX_DELAY_MS * 3)) {
            val start = LoopStartSpec(delayMs = delayMs)
            val (snapshot, row) = pulse(loopDeck(slideCount = 1, periodMs = 4_000L, start = start))
            val slide = snapshot.snapshot.slides.single()
            val bar = row.blocks.single()
            // RenderSession subtracts start.effectiveDelayMs from the live loop clock.
            assertEquals(LoopStartSpec.MAX_DELAY_MS, start.effectiveDelayMs)
            assertEquals(slide.startMs + start.effectiveDelayMs.toInt(), bar.startMs, "Bar start for a $delayMs ms delay")
        }
    }

    @Test
    fun `a shared loop measures its hold from its delayed start`() {
        val (snapshot, row) = pulse(loopDeck(slideCount = 2, periodMs = 5_000L, start = LoopStartSpec(delayMs = 500L)))
        val bar = row.blocks.single()
        assertEquals(500, bar.startMs)
        val lastSlide = snapshot.snapshot.slides.last()
        assertEquals(5_500, lastSlide.endMs, "The second slide holds until one full period after the delayed start")
        assertEquals(lastSlide.endMs, bar.startMs + bar.durationMs)
    }

    @Test
    fun `during the wait the loop origin is the start of its upcoming bar`() {
        val (snapshot, row) = pulse(withStart(LoopStartSpec(after = LoopStartAnchor.TransitionEnd)))
        val transition = snapshot.transitionHeader("s002", "s003")!!
        val transitionEndMs = (transition.startMs + transition.segmentMs).toLong()
        val midTransitionMs = transition.startMs.toLong() + transition.segmentMs / 2
        // The origin lies ahead, so the loop holds its first frame (elapsed time is clamped at 0).
        assertEquals(transitionEndMs, loopBarOriginMs(row, midTransitionMs))
        assertEquals(transitionEndMs, loopBarOriginMs(row, transitionEndMs + 100))
        assertEquals(0L, loopBarOriginMs(row, 10L))
    }

    @Test
    fun `edits normalize the start and drop it at defaults`() {
        val doc = TimelineFixtures.deck().copy(loopConfigs = mapOf(pulseLoopId to LoopConfigSpec(pauseMs = 500L)))
        val after = DocumentTimelineLoopStartEdits.withLoopStart(
            doc,
            pulseLoopId,
            LoopStartSpec(after = LoopStartAnchor.TransitionEnd, beat = 3, delayMs = -20L),
        )
        // A beat without a beat anchor is dropped, and the delay is clamped at 0.
        assertEquals(LoopConfigSpec(pauseMs = 500L, start = LoopStartSpec(after = LoopStartAnchor.TransitionEnd)), after.loopConfigs[pulseLoopId])
        val back = DocumentTimelineLoopStartEdits.withLoopStart(after, pulseLoopId, LoopStartSpec())
        assertEquals(LoopConfigSpec(pauseMs = 500L), back.loopConfigs[pulseLoopId])
        assertTrue(DocumentTimelineLoopStartEdits.withLoopStart(back, pulseLoopId, null) === back)

        val bare = DocumentTimelineLoopStartEdits.withLoopStart(TimelineFixtures.deck(), pulseLoopId, LoopStartSpec(delayMs = 0L))
        assertNull(bare.loopConfigs[pulseLoopId], "The original timing leaves no entry, so saved decks do not change")
    }

    @Test
    fun `the Loop pane shows the start anchor, Build Step, and delay`() = runComposeUiTest {
        val controller = TimelineFixtures.controller(
            withStart(LoopStartSpec(after = LoopStartAnchor.Beat, beat = 1, delayMs = 150L)),
        )
        controller.selectLoop(pulseLoopId)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Column(
                    Modifier.size(360.dp, 600.dp).background(JewelTheme.globalColors.panelBackground)
                        .padding(start = 12.dp, end = 14.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { DocumentTimelineRightInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-loop-start-anchor-$pulseLoopId", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-loop-start-beat-$pulseLoopId", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-scrub-input-loop-start-delay", useUnmergedTree = true).assertTextContains("150", substring = true)

        runOnIdle { controller.setLoopStart(pulseLoopId, LoopStartSpec(after = LoopStartAnchor.TransitionEnd)) }
        waitForIdle()
        onNodeWithTag("ciacola-loop-start-beat-$pulseLoopId", useUnmergedTree = true).assertDoesNotExist()
        assertEquals(
            LoopStartSpec(after = LoopStartAnchor.TransitionEnd),
            controller.store.document.loopConfigs[pulseLoopId]?.start,
        )
    }
}
