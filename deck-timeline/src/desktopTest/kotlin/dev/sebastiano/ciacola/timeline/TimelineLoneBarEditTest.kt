package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.Phases
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextMorphSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A drag of one timeline bar. Each step is written onto the document as the drag began, so each step
 * must also be planned from it: the bar then follows the pointer whatever way the pointer took, and a
 * drag back to the start changes nothing.
 */
class TimelineLoneBarEditTest {

    private fun text(id: String, y: Double, vararg builds: Build, value: String = id, magicMove: MagicMoveNodeMotion? = null) = NodeSpec(
        id = id,
        frame = FrameSpec(x = 0.0, y = y, w = 800.0, h = 80.0),
        text = TextPayload(RichTextValue.Plain(value)),
        builds = builds.toList(),
        magicMove = magicMove,
    )

    /** One slide whose step 1 plays [nodes], then a Magic Move to a slide with `a` and a new element. */
    private fun controller(vararg nodes: NodeSpec): DocumentTimelineController {
        val doc = DeckDocument(
            id = "lone-bar",
            title = "Lone bar",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(ms = 100))),
                    nodes = nodes.toList(),
                    transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
                ),
                SlideSpec(
                    id = "s2",
                    nodes = listOf(
                        text("a", 300.0),
                        text("new", 500.0, magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(delayMs = 200))),
                    ),
                ),
            ),
        )
        return DocumentTimelineController(store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded))
    }

    private fun DocumentTimelineController.build(nodeId: String): DocumentTimelineTrackRef.SlideBuildTrack =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.nodeId == nodeId && it.beatIndex == 1 }

    private fun DocumentTimelineController.transitionBar(nodeId: String): DocumentTimelineTrackRef.TransitionTrackBar =
        snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.TransitionTrackBar>()
            .single { it.nodeId == nodeId }

    /** Resizes the build of [nodeId] to each of [spans] in one drag; returns the bar's length after each step. */
    private fun DocumentTimelineController.resizeSteps(nodeId: String, spans: List<Int>): List<Int> {
        assertTrue(beginGesture("Resize"))
        val shown = spans.map { span ->
            assertTrue(resizeTrackBarDuration(build(nodeId), span, useActiveGesture = true))
            build(nodeId).trackPlan.durationMs
        }
        commitActiveGesture()
        return shown
    }

    @Test
    fun `a drag back to the start pins nothing and adds no undo step`() {
        val c = controller(
            text("a", 0.0, Build.Enter(beat = 1, effect = "dissolve")),
            text("b", 100.0, Build.Enter(beat = 1, effect = "dissolve")),
        )
        val initial = c.store.document
        val drags = listOf<Triple<String, () -> DocumentTimelineTrackRef, Boolean>>(
            Triple("move a build", { c.build("b") }, false),
            Triple("resize a build", { c.build("b") }, true),
            Triple("move a travelling element", { c.transitionBar("a") }, false),
            Triple("resize a travelling element", { c.transitionBar("a") }, true),
        )
        for ((name, ref, resize) in drags) {
            val plan = ref().barPlan!!
            val start = if (resize) plan.durationMs else plan.startMs
            fun step(ms: Int) = if (resize) {
                c.resizeTrackBarDuration(ref(), ms, useActiveGesture = true)
            } else {
                c.dragTrackBarStart(ref(), ms, useActiveGesture = true)
            }
            assertTrue(c.beginGesture(name))
            assertTrue(step(start + 150), name)
            assertNotEquals(initial, c.store.document, "$name: the drag edits")
            assertTrue(step(start), name)
            c.commitActiveGesture()
            assertEquals(initial, c.store.document, "$name: nothing is pinned")
            assertEquals(emptyList(), c.store.undoHistoryLabels(), "$name: no undo step")
        }
    }

    @Test
    fun `resizing whole-text typing follows the pointer`() {
        val c = controller(text("a", 0.0, Build.Enter(beat = 1, effect = "keyboard", durationMs = 1_000), value = "typing every letter"))
        assertEquals(1_000, c.build("a").trackPlan.durationMs)
        val spans = listOf(1_200, 1_200, 700, 1_300)
        assertEquals(spans, c.resizeSteps("a", spans))
        assertEquals(1, c.store.undoHistoryLabels().size)
    }

    private fun DocumentTimelineController.letterStarts(): Map<String, Int> =
        build("a").trackPlan.pieces!!.slots.associate { it.address to it.startMs }

    private fun typing(durationMs: Int?, stagger: Stagger? = null) =
        controller(text("a", 0.0, Build.Enter(beat = 1, effect = "keyboard", durationMs = durationMs, stagger = stagger), value = "abcdefghijkl"))

    @Test
    fun `a dragged letter of typing with a duration stays where it is dropped`() {
        val c = typing(2_000)
        val before = c.letterStarts()
        assertEquals(928, before["f#0"])
        assertTrue(c.beginGesture("Drag text fragment"))
        for (ms in listOf(940, 978)) {
            assertTrue(c.setFragmentManualDelay(c.build("a"), "f#0", ms, useActiveGesture = true))
            assertEquals(before + ("f#0" to ms), c.letterStarts())
        }
        c.commitActiveGesture()
        assertEquals(before + ("f#0" to 978), c.letterStarts())
    }

    @Test
    fun `shortening a typing bar that ends with a hand-set letter does not spread the others`() {
        for ((durationMs, typedMs) in listOf(1_000 to 1_000, null to 569)) {
            val c = typing(durationMs, Stagger(manual = mapOf("l#0" to 1_500)))
            val before = c.letterStarts()
            assertEquals(1_550, c.build("a").trackPlan.durationMs)
            assertEquals(listOf(1_550), c.resizeSteps("a", listOf(1_400)))
            assertEquals(before, c.letterStarts(), "duration $durationMs")
            assertEquals(typedMs, c.store.document.slides[0].nodes.single().builds.single().durationMs)
            // Longer than the hand-set letter, the bar follows the pointer again.
            assertEquals(listOf(1_700), c.resizeSteps("a", listOf(1_700)))
            assertEquals(1_500, c.letterStarts()["l#0"])
        }
    }

    @Test
    fun `resizing a chart delivered piece after piece follows the pointer`() {
        val chart = NodeSpec(
            id = "k",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 800.0, h = 450.0),
            chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400, by = DeliveryBy.Set)),
        )
        val c = controller(chart)
        val pieces = c.build("k").trackPlan.pieces!!.slots.size
        assertTrue(pieces > 1)
        assertEquals(400 * pieces, c.build("k").trackPlan.durationMs)
        val spans = listOf(500, 500, 300, 600).map { it * pieces }
        assertEquals(spans, c.resizeSteps("k", spans))
        assertEquals(600, c.store.document.slides[0].nodes.single().builds.single().durationMs)
    }

    @Test
    fun `resizing a text morph past a fixed phase follows the pointer`() {
        fun morph() = controller(
            text(
                "a", 0.0,
                Build.Change(
                    beat = 1,
                    set = buildJsonObject { put("text", buildJsonObject { put("value", "one four three") }) },
                    durationMs = 2_000,
                    morph = TextMorphSpec(phases = Phases(exit = Timing(durationMs = 1_000))),
                ),
                value = "one two three",
            ),
        )
        val c = morph()
        // Exit 0..1000, move 500..1700, enter 1300..2100.
        assertEquals(2_100, c.build("a").trackPlan.durationMs)
        // 1100 is reached with a shorter base duration, 960 only by trimming the phases.
        assertEquals(listOf(1_100, 960), c.resizeSteps("a", listOf(1_100, 960)))

        val direct = morph()
        direct.resizeSteps("a", listOf(960))
        assertEquals(direct.store.document, c.store.document, "the result does not depend on the pointer's way there")
    }

    @Test
    fun `pinning the planned delay of a build with its own delay keeps its start`() {
        val c = controller(
            text("a", 0.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, delayMs = 200)),
            text("b", 100.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, delayMs = 200)),
        )
        for (id in listOf("a", "b")) {
            val start = c.build(id).trackPlan.startMs
            val planned = c.plannedNodeDelayMs("s1", 1, id)
            assertEquals(start - 200, planned, "$id: the stagger offset, without the build's own delay")
            assertTrue(c.setBeatNodeManualDelay("s1", 1, id, planned))
            assertEquals(start, c.build(id).trackPlan.startMs, "$id: the bar stays where it was")
        }
    }

    @Test
    fun `pinning the planned delay of an unmatched element with its own delay keeps its start`() {
        val c = controller(text("a", 0.0))
        assertEquals(200, c.transitionBar("new").trackPlan.startMs)
        val planned = c.plannedTransitionNodeDelayMs("s1", "s2", "new")
        assertEquals(0, planned)
        assertTrue(c.setTransitionNodeManualDelay("s1", "new", planned))
        assertEquals(200, c.transitionBar("new").trackPlan.startMs, "the bar stays where it was")
    }

    @Test
    fun `a bar is marked as placed by hand only where that start counts`() {
        val c = controller(
            text("a", 0.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)),
            text("b", 100.0, Build.Enter(beat = 1, effect = "dissolve", durationMs = 300, after = "a")),
        )
        assertTrue(c.setBeatNodeManualDelay("s1", 1, "a", 100))
        assertTrue(c.setBeatNodeManualDelay("s1", 1, "b", 900))
        assertTrue(c.setTransitionNodeManualDelay("s1", "a", 50))
        assertEquals(400, c.build("b").trackPlan.startMs, "b starts when a ends")
        assertEquals(
            listOf(true, false, true),
            listOf(c.build("a"), c.build("b"), c.transitionBar("a")).map { hasManualStaggerOverride(c.store.document, it) },
            "a on the step, b on the step, a in the transition",
        )
    }
}
