package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MorphBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SlotPhase
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.math.abs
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
    fun resizingADefaultMagicMoveMorphWritesOnlyThatElementsDuration() {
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
        assertEquals(500, tr.durationMs, "The shared transition duration is untouched")
        assertEquals(800, tr.elements["t"]?.durationMs, "The element owns its new duration")
        assertNull(tr.phases?.move?.durationMs, "No move override: the defaults stay proportional")
        assertEquals(800, ref().trackPlan.durationMs)

        // A second resize still scales the whole sequence.
        assertTrue(controller.resizeTrackBarDuration(ref(), 600, useActiveGesture = false))
        assertEquals(600, ref().trackPlan.durationMs)
    }

    /** [doc] with the Change's morph set to [morph]. */
    private fun docWithMorph(morph: TextMorphSpec): DeckDocument {
        val base = doc()
        val node = base.slides[0].nodes.single()
        return base.copy(
            slides = listOf(
                base.slides[0].copy(
                    nodes = listOf(node.copy(builds = listOf((node.builds.single() as Build.Change).copy(morph = morph)))),
                ),
            ),
        )
    }

    @Test
    fun aHandPlacedWordIsNotThePhaseDelay() {
        val probe = DocumentTimelineController(store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded))
        val slots = probe.morphRef().trackPlan.pieces!!.slots
        val exiting = slots.single { it.phase == SlotPhase.Exit }.address
        val entering = slots.single { it.phase == SlotPhase.Enter }.address
        // Every exiting and entering word is placed by hand; Exit also has an explicit delay of 0.
        val morph = TextMorphSpec(
            phases = Phases(exit = Timing(delayMs = 0)),
            stagger = Stagger(manual = mapOf(exiting to 600, entering to 700)),
        )
        val store = DeckDocumentStore(docWithMorph(morph), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)

        val phases = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(0, phases.exit.delayMs, "The explicit exit delay, not the hand-placed word")
        assertEquals(300, phases.enter.delayMs, "Enter keeps its default place in the sequence")

        // The Animate pane writes the shown delay back with a duration edit: nothing else moves.
        controller.updateTextMorphPhaseTiming(
            controller.morphRef(),
            SlotPhase.Exit,
            delayMs = phases.exit.delayMs,
            durationMs = 300,
        )
        val written = (store.document.slides[0].nodes.single().builds.single() as Build.Change).morph!!.phases!!
        assertEquals(Timing(delayMs = 0, durationMs = 300), written.exit?.copy(curve = null))
        assertNull(written.move, "The move phase stays on its default")
        assertNull(written.enter, "The enter phase stays on its default")
    }

    /** "one two three" changing to "one": two exiting words that cascade, with [morph]. */
    private fun twoExitingWordsDoc(morph: TextMorphSpec?): DeckDocument {
        val base = doc()
        val node = base.slides[0].nodes.single()
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject { put("text", buildJsonObject { put("value", "one") }) },
            durationMs = 500,
            morph = morph,
        )
        return base.copy(slides = listOf(base.slides[0].copy(nodes = listOf(node.copy(builds = listOf(change))))))
    }

    @Test
    fun aCascadedWordAfterAHandPlacedOneIsNotThePhaseDelay() {
        val probe = DocumentTimelineController(store = DeckDocumentStore(twoExitingWordsDoc(null), initialLoad = DeckLoadState.Loaded))
        val (first, second) = probe.morphRef().trackPlan.pieces!!.slots.filter { it.phase == SlotPhase.Exit }.map { it.address }
        // Exit starts at 0 and cascades by 50 ms; the first word is placed by hand at 0, so the
        // second plays at 0 + 50 ms.
        val morph = TextMorphSpec(
            phases = Phases(exit = Timing(delayMs = 0)),
            stagger = Stagger(ms = 50, manual = mapOf(first to 0)),
        )
        val store = DeckDocumentStore(twoExitingWordsDoc(morph), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun secondStart() = controller.morphRef().trackPlan.pieces!!.slots.single { it.address == second }.startMs
        assertEquals(50, secondStart())

        // Each resize writes the shown delay back. Repeating it must not add the offset again.
        for (durationMs in listOf(300, 400, 250)) {
            val phases = controller.resolvedTextMorphPhases(controller.morphRef())
            assertEquals(0, phases.exit.delayMs, "The phase's own delay, not the cascaded word's start")
            controller.updateTextMorphPhaseTiming(controller.morphRef(), SlotPhase.Exit, delayMs = phases.exit.delayMs, durationMs = durationMs)
            assertEquals(50, secondStart(), "The cascaded word keeps its place after a ${durationMs} ms resize")
        }
        val written = (store.document.slides[0].nodes.single().builds.single() as Build.Change).morph!!.phases!!
        assertEquals(0, written.exit?.delayMs)
        val after = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(0, after.exit.delayMs)
        assertEquals(250, after.exit.durationMs)
        assertEquals(125, after.move.delayMs, "Move starts halfway through the exit, with no stagger offset added")
    }

    @Test
    fun shrinkingAMorphWhoseDefaultSpringMoveEndsLastMovesTheSpringEarlier() {
        // Removal only: Exit then a spring Move whose start chains on the exit (no delay set).
        val morph = TextMorphSpec(phases = Phases(move = Timing(curve = Curve.Spring(0.8, 420.0))))
        val store = DeckDocumentStore(twoExitingWordsDoc(morph), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val slots = controller.morphRef().trackPlan.pieces!!.slots
        assertEquals(SlotPhase.Move, slots.maxBy { it.endMs }.phase, "The spring move ends the bar")
        val before = controller.morphRef().trackPlan.durationMs
        val springStart = slots.single { it.address == "@size" }.startMs

        val target = before - 60
        assertTrue(controller.resizeTrackBarDuration(controller.morphRef(), target, useActiveGesture = false))
        val after = controller.morphRef().trackPlan
        assertTrue(abs(after.durationMs - target) <= 1, "The bar ends where it was dropped: ${after.durationMs}")
        val build = store.document.slides[0].nodes.single().builds.single() as Build.Change
        assertTrue(build.durationMs!! < 500, "A shorter base moves the spring earlier: ${build.durationMs}")
        assertNull(build.morph?.phases?.move?.delayMs, "The spring keeps its chained start")
        assertTrue(after.pieces!!.slots.single { it.address == "@size" }.startMs < springStart)
    }

    @Test
    fun growingADefaultMorphPastTwoMinutesKeepsTheRequestedLength() {
        val store = DeckDocumentStore(doc(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.resizeTrackBarDuration(controller.morphRef(), 150_000, useActiveGesture = false))
        assertTrue(abs(controller.morphRef().trackPlan.durationMs - 150_000) <= 1, "Not cut to 120 s")
        val build = store.document.slides[0].nodes.single().builds.single() as Build.Change
        assertEquals(150_000, build.durationMs, "The base of an all-default morph is its span")
    }

    @Test
    fun theBaseSearchBracketsAnyTargetAndSaysWhenNoBaseReachesIt() {
        assertEquals(150_000, TextMorphResizePlanner.baseForSpan(150_000) { it })
        assertEquals(5_000_000, TextMorphResizePlanner.baseForSpan(10_000_000) { it * 2 })
        assertNull(TextMorphResizePlanner.baseForSpan(100) { 500 + it }, "Shorter than the span at D = 0")
        assertNull(TextMorphResizePlanner.baseForSpan(1_000) { 500 }, "A span that never grows")
        assertNull(TextMorphResizePlanner.baseForSpan(1_000) { if (it < 10) 500 else 2_000 }, "A span that jumps past it")
        assertFalse(TextMorphResizePlanner.baseForSpan(2_000) { if (it < 10) 500 else 2_000 } == null)
    }

    @Test
    fun resizingADefaultMagicMoveMorphPastTenSecondsKeepsTheRequestedLength() {
        fun textNode(text: String) = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain(text)),
        )
        val deck = DeckDocument(
            id = "mm-long",
            title = "Long Magic Move",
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

        assertTrue(controller.resizeTrackBarDuration(ref(), 15_000, useActiveGesture = false))
        // The resize is the element's own duration, so the shared transition keeps its 500 ms.
        val transition = store.document.slides[0].transition!!
        assertEquals(15_000, transition.elements["t"]?.durationMs, "No 10 s cap on a timeline resize")
        assertEquals(500, transition.durationMs)
        assertEquals(15_000, ref().trackPlan.durationMs, "The bar is as long as requested")
    }

    @Test
    fun resizingAMorphWithAnExplicitMovePhaseEndsAtTheRequestedLength() {
        fun textNode(text: String) = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain(text)),
        )
        val deck = DeckDocument(
            id = "mm-move-phase",
            title = "Explicit move phase",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(textNode("one two")),
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        phases = Phases(move = Timing(durationMs = 500, curve = Curve.Linear)),
                    ),
                ),
                SlideSpec(id = "s2", nodes = listOf(textNode("one three"))),
            ),
        )
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun ref() = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "s1" && it.nodeId == "t" && it.isTextMorph }

        assertTrue(controller.resizeTrackBarDuration(ref(), 1_900, useActiveGesture = false))
        val transition = store.document.slides[0].transition!!
        assertTrue(transition.elements["t"]?.durationMs != null, "The resize is the element's own duration")
        assertEquals(500, transition.phases?.move?.durationMs, "The shared move phase is untouched")
        assertEquals(1_900, ref().trackPlan.durationMs, "The bar ends at the requested length")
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

    @Test
    fun editingOnePhaseKeepsTheOnesInheritedFromTheStep() {
        val base = doc()
        val stepPhases = Phases(
            move = Timing(delayMs = 300, durationMs = 800),
            enter = Timing(delayMs = 900, durationMs = 250),
        )
        val deck = base.copy(slides = listOf(base.slides[0].copy(beats = listOf(BeatSpec(), BeatSpec(phases = stepPhases)))))
        val store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val before = controller.resolvedTextMorphPhases(controller.morphRef())
        // The bar starts with the step's move phase, and its phases count from there.
        assertEquals(300, controller.morphRef().trackPlan.startMs)
        assertEquals(0, before.move.delayMs)
        assertEquals(600, before.enter.delayMs)

        assertTrue(controller.updateTextMorphPhaseTiming(controller.morphRef(), SlotPhase.Exit, durationMs = 120))
        val after = controller.resolvedTextMorphPhases(controller.morphRef())
        assertEquals(120, after.exit.durationMs)
        assertEquals(before.move, after.move, "Move keeps the step's timing")
        assertEquals(before.enter, after.enter, "Enter keeps the step's timing")
        assertEquals(stepPhases, store.document.slides[0].beats[1].phases, "The step itself does not change")
    }

    @Test
    fun editingOnePhaseKeepsTheOnesInheritedFromTheTransition() {
        fun textNode(text: String) = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 80.0),
            text = TextPayload(RichTextValue.Plain(text)),
        )
        val deck = DeckDocument(
            id = "mm-inherit",
            title = "Inherited phases",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(textNode("one two three")),
                    transition = TransitionSpec(
                        type = TransitionType.MagicMove,
                        durationMs = 500,
                        phases = Phases(
                            move = Timing(delayMs = 100, durationMs = 800),
                            enter = Timing(delayMs = 900, durationMs = 250),
                        ),
                    ),
                ),
                SlideSpec(id = "s2", nodes = listOf(textNode("one four three"))),
            ),
        )
        val controller = DocumentTimelineController(store = DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded))
        fun ref() = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.fromSlideId == "s1" && it.nodeId == "t" && it.isTextMorph }
        val before = controller.resolvedTextMorphPhases(ref())
        assertEquals(800, before.move.durationMs)
        assertEquals(800, before.enter.delayMs, "Counted from the start of the element's bar")

        assertTrue(controller.updateTextMorphPhaseTiming(ref(), SlotPhase.Exit, durationMs = 120))
        val after = controller.resolvedTextMorphPhases(ref())
        assertEquals(120, after.exit.durationMs)
        assertEquals(before.move, after.move, "Move keeps the transition's timing")
        assertEquals(before.enter, after.enter, "Enter keeps the transition's timing")
    }

    /** [doc] with the morph set in the Change's own patch: by letter, with a 40 ms stagger. */
    private fun docWithMorphInThePatch(): DeckDocument {
        val base = doc()
        val node = base.slides[0].nodes.single()
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put(
                    "text",
                    buildJsonObject {
                        put("value", "one four three")
                        put(
                            "morph",
                            buildJsonObject {
                                put("by", "character")
                                put("stagger", buildJsonObject { put("ms", 40) })
                            },
                        )
                    },
                )
            },
            durationMs = 500,
        )
        return base.copy(slides = listOf(base.slides[0].copy(nodes = listOf(node.copy(builds = listOf(change))))))
    }

    @Test
    fun editingAPhaseKeepsTheMorphThePatchSets() {
        val store = DeckDocumentStore(docWithMorphInThePatch(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertEquals(40, controller.currentTextMorphSpec(controller.morphRef())?.stagger?.ms, "The pane shows the stagger that plays")

        assertTrue(controller.updateTextMorphPhaseTiming(controller.morphRef(), SlotPhase.Exit, durationMs = 120))
        val morph = (store.document.slides[0].nodes.single().builds.single() as Build.Change).morph!!
        assertEquals(MorphBy.Character, morph.by, "Still by letter")
        assertEquals(40, morph.stagger?.ms)
    }

    @Test
    fun editingTheStaggerKeepsTheMorphThePatchSets() {
        val store = DeckDocumentStore(docWithMorphInThePatch(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        assertTrue(controller.updateTextMorphStagger(controller.morphRef(), reverse = true))
        val morph = (store.document.slides[0].nodes.single().builds.single() as Build.Change).morph!!
        assertEquals(MorphBy.Character, morph.by, "Still by letter")
        assertEquals(40, morph.stagger?.ms)
        assertEquals(true, morph.stagger?.reverse)
    }
}
