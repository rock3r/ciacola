package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The timing of a text that a Build Step changes: every change that morphs the text follows its morph settings. */
class TextChangeTimingTest {

    private val morph = TextMorphSpec(
        by = MorphBy.Word,
        phases = Phases(move = Timing(delayMs = 400, durationMs = 300)),
        stagger = Stagger(ms = 200),
    )

    private fun change(set: String, morph: TextMorphSpec? = null) =
        Build.Change(beat = 1, durationMs = 600, curve = Curve.Linear, morph = morph, set = Json.parseToJsonElement(set).jsonObject)

    private fun text(vararg builds: Build) = NodeSpec(
        id = "text",
        frame = FrameSpec(0.0, 0.0, 400.0, 100.0),
        text = TextPayload(RichTextValue.Plain("Alpha Beta"), size = 40.0),
        builds = builds.toList(),
    )

    private fun tracks(vararg nodes: NodeSpec, phases: Phases? = null): List<TrackPlan> = SegmentPlanner.planSegment(
        DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec(phases = phases)), nodes = nodes.toList()))),
        slideId = "s",
        beat = 1,
    ).tracks

    private fun TrackPlan.starts(phase: SlotPhase) = assertNotNull(pieces).slots.filter { it.phase == phase }.map { startMs + it.startMs }.distinct()

    @Test
    fun `a change of any text style follows the morph`() {
        val color = tracks(text(change("""{"text":{"color":"#FF0000"}}""", morph))).single()
        assertEquals(900, color.endMs, "the second word starts at 400 + 200 ms and moves for 300 ms")
        val styles = listOf(
            """"italic":true""",
            """"font":"Inter"""",
            """"tracking":0.1""",
            """"lineHeight":1.5""",
            """"align":"center"""",
            """"style":"title"""",
        )
        for (style in styles) {
            val track = tracks(text(change("""{"text":{$style}}""", morph))).single()
            assertEquals(color.pieces, track.pieces, style)
            assertEquals(color.endMs, track.endMs, style)
        }
    }

    @Test
    fun `a change that keeps the letters as they are has no pieces`() {
        for (set in listOf("""{"text":{"axes":{"wdth":80}}}""", """{"text":{"surface":{"fill":"#FF0000"}}}""", """{"opacity":0.5}""")) {
            val track = tracks(text(change(set, morph))).single()
            assertNull(track.pieces, set)
            assertEquals(600, track.endMs, set)
        }
    }

    @Test
    fun `the delay of a phase of the step counts once`() {
        val box = NodeSpec(
            id = "box",
            frame = FrameSpec(0.0, 0.0, 100.0, 100.0),
            shape = ShapePayload(ShapeGeometry.Rect),
            builds = listOf(change("""{"frame":{"x":50}}""")),
        )
        val phases = Phases(move = Timing(delayMs = 200), enter = Timing(delayMs = 350))
        val byId = tracks(text(change("""{"text":{"value":"Alpha Gamma"}}""")), box, phases = phases).associateBy { it.nodeId }
        val words = byId.getValue("text")
        assertEquals(200, byId.getValue("box").startMs)
        assertEquals(listOf(200), words.starts(SlotPhase.Move), "the kept word moves with the box")
        assertEquals(listOf(350), words.starts(SlotPhase.Enter), "the new word starts at the delay of its phase")
    }

    @Test
    fun `a phase without a delay keeps its place in the order`() {
        val phases = Phases(move = Timing(delayMs = 200, durationMs = 300), enter = Timing(durationMs = 250))
        val step = tracks(text(change("""{"text":{"value":"Alpha Gamma"}}""")), phases = phases).single()
        assertEquals(listOf(400), step.starts(SlotPhase.Enter), "two thirds into the move, which plays from 200 to 500 ms")

        fun slide(id: String, value: String) = SlideSpec(
            id = id,
            nodes = listOf(text().copy(text = TextPayload(RichTextValue.Plain(value), size = 40.0))),
            transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600, curve = Curve.Linear, phases = phases),
        )
        val from = slide("a", "Alpha Beta")
        val to = slide("b", "Alpha Gamma")
        val move = SegmentPlanner.planTransition(DeckDocument(id = "d", slides = listOf(from, to)), "a", "b").tracks.single { it.pieces != null }
        assertEquals(listOf(400), move.starts(SlotPhase.Enter), "the same in a Magic Move")
    }

    @Test
    fun `a text that waits for another animation keeps its timing`() {
        val phases = Phases(move = Timing(delayMs = 200))
        val (move, words) = tracks(text(change("""{"frame":{"x":50}}"""), change("""{"text":{"value":"Alpha Gamma"}}""")), phases = phases)
            .sortedBy { it.startMs }
        assertTrue(words.isSequenced)
        assertEquals(move.endMs, words.startMs)
        assertEquals(listOf(move.endMs + 200), words.starts(SlotPhase.Move))
    }
}
