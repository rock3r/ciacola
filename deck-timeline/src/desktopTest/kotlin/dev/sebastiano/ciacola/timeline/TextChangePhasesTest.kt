package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Studio's edits of a text change on a step whose phases have delays. */
class TextChangePhasesTest {

    private fun controller(set: String, phases: Phases? = null) = DocumentTimelineController(
        DeckDocumentStore(
            DeckDocument(
                id = "d",
                slides = listOf(
                    SlideSpec(
                        id = "s",
                        beats = listOf(BeatSpec(), BeatSpec(phases = phases)),
                        nodes = listOf(
                            NodeSpec(
                                id = "text",
                                frame = FrameSpec(0.0, 0.0, 400.0, 100.0),
                                text = TextPayload(RichTextValue.Plain("Alpha Beta"), size = 40.0),
                                builds = listOf(
                                    Build.Change(beat = 1, durationMs = 600, curve = Curve.Linear, set = Json.parseToJsonElement(set).jsonObject),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            initialLoad = DeckLoadState.Loaded,
        ),
    )

    private fun DocumentTimelineController.ref() =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>().single()

    /** When each phase starts on the step. */
    private fun DocumentTimelineController.starts(): Map<SlotPhase, Int> = ref().trackPlan.let { track ->
        track.pieces!!.slots.groupBy { it.phase }.mapValues { (_, slots) -> track.startMs + slots.minOf { it.startMs } }
    }

    private val delayed = Phases(move = Timing(delayMs = 200), enter = Timing(delayMs = 350))

    @Test
    fun `an edit of one phase keeps the start of the others`() {
        val c = controller("""{"text":{"value":"Alpha Gamma"}}""", delayed)
        val before = c.starts()
        assertEquals(200, before[SlotPhase.Move])
        assertEquals(350, before[SlotPhase.Enter])
        assertEquals(0, c.resolvedTextMorphPhases(c.ref()).move.delayMs, "the bar starts with the move")
        c.updateTextMorphPhaseTiming(c.ref(), SlotPhase.Enter, durationMs = 500)
        assertEquals(before, c.starts())
    }

    @Test
    fun `a longer bar keeps its start`() {
        val c = controller("""{"text":{"value":"Alpha Gamma"}}""", delayed)
        val span = c.ref().trackPlan.durationMs
        assertTrue(c.resizeTrackBarDuration(c.ref(), span + 300, useActiveGesture = false))
        assertEquals(200, c.ref().trackPlan.startMs)
        assertEquals(span + 300, c.ref().trackPlan.durationMs)
        assertEquals(200, c.starts()[SlotPhase.Move])
    }

    @Test
    fun `a change of the italic style has phases to edit`() {
        val c = controller("""{"text":{"italic":true}}""")
        assertTrue(c.ref().isTextMorph)
        c.updateTextMorphPhaseTiming(c.ref(), SlotPhase.Move, delayMs = 250)
        assertEquals(250, c.starts()[SlotPhase.Move])
    }
}
