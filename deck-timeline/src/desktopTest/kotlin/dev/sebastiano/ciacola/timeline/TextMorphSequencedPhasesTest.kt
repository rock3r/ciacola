package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Studio's view and edits of a text morph that uses the default exit → move → enter sequence. */
class TextMorphSequencedPhasesTest {

    private fun doc() = DeckDocument(
        id = "seq",
        title = "Sequenced",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
                        text = TextPayload(RichTextValue.Plain("one two three")),
                        builds = listOf(
                            Build.Change(
                                beat = 1,
                                set = buildJsonObject { put("text", buildJsonObject { put("value", "one four three") }) },
                                durationMs = 500,
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun DocumentTimelineController.morphRef() = snapshot.trackRefsByTrackId.values
        .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        .single { it.nodeId == "t" && it.beatIndex == 1 }

    @Test
    fun inspectorShowsTheStaggeredDefaults() {
        val controller = DocumentTimelineController(store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded))
        val phases = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(0, phases.exit.delayMs)
        assertEquals(200, phases.exit.durationMs)
        assertEquals(100, phases.move.delayMs)
        assertEquals(300, phases.move.durationMs)
        assertEquals(300, phases.enter.delayMs)
        assertEquals(200, phases.enter.durationMs)
    }

    @Test
    fun resizingADefaultMorphScalesTheWholeSequence() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertEquals(500, controller.morphRef().trackPlan.durationMs)

        assertTrue(controller.resizeTrackBarDuration(controller.morphRef(), 800, useActiveGesture = false))
        val build = store.document.slides[0].nodes.single().builds.single() as Build.Change
        assertEquals(800, build.durationMs, "Only the base duration changes")
        assertNull(build.morph?.phases, "Defaults stay defaults, so they keep scaling together")
        assertEquals(800, controller.morphRef().trackPlan.durationMs)

        val phases = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(160, phases.move.delayMs)
        assertEquals(480, phases.enter.delayMs)
    }

    @Test
    fun resizingKeepsAManuallyPlacedWordAtItsAbsoluteStart() {
        // Place the entering word by hand at 600 ms: the bar then ends at 600 + 200 = 800 ms.
        val probe = DocumentTimelineController(store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded))
        val entering = probe.morphRef().trackPlan.pieces!!.slots.single { it.phase == SlotPhase.Enter }.address
        val manual = TextMorphSpec(stagger = Stagger(manual = mapOf(entering to 600)))
        val base = doc()
        val node = base.slides[0].nodes.single()
        val withManual = base.copy(
            slides = listOf(
                base.slides[0].copy(
                    nodes = listOf(node.copy(builds = listOf((node.builds.single() as Build.Change).copy(morph = manual)))),
                ),
            ),
        )
        val store = DeckDocumentStore(withManual, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertEquals(800, controller.morphRef().trackPlan.durationMs)

        assertTrue(controller.resizeTrackBarDuration(controller.morphRef(), 1_000, useActiveGesture = false))
        assertEquals(1_000, controller.morphRef().trackPlan.durationMs, "The replanned bar ends where it was dropped")
        val slot = controller.morphRef().trackPlan.pieces!!.slots.single { it.address == entering }
        assertEquals(600, slot.startMs, "The manual start does not move")
    }

    @Test
    fun resizingADefaultMagicMoveMorphWritesTheTransitionDuration() {
        fun textNode(text: String) = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain(text)),
        )
        val deck = DeckDocument(
            id = "mm",
            title = "Magic Move",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(textNode("one two three")),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 500),
                ),
                SlideSpec(id = "s2", nodes = listOf(textNode("one four three"))),
            ),
        )
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun ref() = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "s1" && it.nodeId == "t" && it.isTextMorph }
        assertEquals(500, ref().trackPlan.durationMs)

        assertTrue(controller.resizeTrackBarDuration(ref(), 800, useActiveGesture = false))
        val tr = store.document.slides[0].transition!!
        assertEquals(800, tr.durationMs)
        assertNull(tr.phases?.move?.durationMs, "No move override: the defaults stay proportional")
        assertEquals(800, ref().trackPlan.durationMs)

        // A second resize still scales the whole sequence.
        assertTrue(controller.resizeTrackBarDuration(ref(), 600, useActiveGesture = false))
        assertEquals(600, ref().trackPlan.durationMs)
    }

    @Test
    fun editingOnePhaseKeepsTheOthersSequenced() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val ref = controller.morphRef()
        controller.updateTextMorphPhaseTiming(ref, SlotPhase.Exit, delayMs = 0, durationMs = 400)
        val phases = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(400, phases.exit.durationMs)
        assertEquals(200, phases.move.delayMs, "Move still starts halfway through the longer exit")
    }
}
