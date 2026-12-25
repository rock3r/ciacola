package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Paste Animations keeps the order of a step: what waited for the old animations waits for the pasted ones. */
class PastedBuildWaitsTest {

    private fun enter(id: String? = null, after: String? = null, durationMs: Int = 300, beat: Int = 1) =
        Build.Enter(beat = beat, id = id, effect = "dissolve", after = after, durationMs = durationMs)

    private fun pulse(id: String? = null, after: String? = null, durationMs: Int = 200, beat: Int = 1) =
        Build.Emphasis(beat = beat, id = id, effect = "pulse", after = after, durationMs = durationMs)

    private fun turn(beat: Int = 1, after: String? = null) =
        Build.Change(beat = beat, id = "turn", set = buildJsonObject { put("rotation", 45) }, after = after, durationMs = 100)

    /** Builds in one bar on step 1 and the other one on step 2. */
    private fun overTwoSteps(after: String? = null) =
        Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, after = after, durationMs = 300)

    private fun chart(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 600.0, 400.0),
        chart = ChartPayload(type = ChartType.Bar, categories = listOf("A", "B"), series = listOf(ChartSeries("x", listOf(1.0, 2.0)))),
        builds = builds.toList(),
    )

    private fun box(id: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 50.0, 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
        builds = builds.toList(),
    )

    private fun deck(vararg nodes: NodeSpec, manual: Map<String, Int> = emptyMap()) = DeckDocument(
        id = "paste-waits",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec(stagger = Stagger(manual = manual).takeIf { manual.isNotEmpty() }), BeatSpec()),
                nodes = nodes.toList(),
            ),
        ),
    )

    /** Copies the animations of `source` and pastes them onto `title`, as the commands do. */
    private fun paste(document: DeckDocument): DeckDocumentStore {
        val store = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        controller.updatePresentedLocation("s", 0, 0)
        controller.selectTracksForNode("s", "source")
        assertTrue(controller.copyBuildsOfInspectedNode())
        controller.selectTracksForNode("s", "title")
        assertNotNull(controller.pasteBuildsOntoInspectedNode())
        return store
    }

    /** Where the animations of each element start on step [beat], in list order. The deck has no broken `after`. */
    private fun DeckDocument.starts(beat: Int = 1): Map<String, List<Int>> {
        val issues = DeckDocumentCodec.validate(this).map { it.code }.filter { it.startsWith("AFTER_") || it.startsWith("DANGLING_AFTER") }
        assertEquals(emptyList(), issues)
        return SegmentPlanner.planSegment(this, "s", beat).tracks.groupBy { it.nodeId }.mapValues { (_, tracks) -> tracks.map { it.startMs } }
    }

    @Test
    fun `an element that waited for the replaced animation waits for the pasted one, and one undo takes that back`() {
        for (after in listOf("title", "title#in")) {
            val before = deck(box("source", enter(durationMs = 800)), box("title", enter("in")), box("body", enter(after = after)))
            assertEquals(listOf(300), before.starts()["body"])
            val store = paste(before)
            assertEquals(listOf(800), store.document.starts()["body"], after)
            store.undo()
            assertEquals(before, store.document)
        }
    }

    @Test
    fun `an element waits for the last pasted animation when it waited for the last replaced one`() {
        val before = deck(box("source", enter(durationMs = 800), pulse()), box("title", enter("in")), box("body", enter(after = "title#in")))
        assertEquals(listOf(1_000), paste(before).document.starts()["body"])
    }

    @Test
    fun `the first pasted animation waits for what the replaced one waited for`() {
        val before = deck(
            box("source", enter(durationMs = 800)),
            box("first", enter()),
            box("title", enter("in", after = "first")),
            box("body", enter(after = "title")),
        )
        val pasted = paste(before).document.starts()
        assertEquals(listOf(300), pasted["title"])
        assertEquals(listOf(1_100), pasted["body"])
    }

    @Test
    fun `pasting the same animations keeps every start`() {
        val before = deck(
            box("source", enter(), pulse()),
            box("first", enter()),
            box("title", enter("in", after = "first"), turn(), pulse("out")),
            box("early", enter(after = "title#in")),
            box("middle", enter(after = "title#turn")),
            box("late", enter(after = "title")),
        )
        val starts = before.starts()
        assertEquals(listOf(300, 600, 700), starts["title"])
        assertEquals(listOf(listOf(600), listOf(700), listOf(900)), listOf("early", "middle", "late").map { starts[it] })
        assertEquals(starts, paste(before).document.starts())
    }

    @Test
    fun `on a step without a pasted animation, an element waits for what the deleted one waited for`() {
        val before = deck(
            box("source", enter(durationMs = 800)),
            box("first", pulse(beat = 2)),
            box("title", enter("in"), pulse(after = "first", beat = 2)),
            box("body", enter(after = "title"), pulse(after = "title", beat = 2)),
        )
        val pasted = paste(before).document
        assertEquals(listOf(800), pasted.starts(1)["body"])
        assertEquals(listOf(200), pasted.starts(2)["body"])
    }

    @Test
    fun `a hand-set start that comes with the copy wins over the wait of the replaced animation`() {
        val before = deck(
            box("source", enter()),
            box("first", enter()),
            box("title", enter("in", after = "first")),
            box("body", enter(after = "title")),
            manual = mapOf("source" to 800),
        )
        val pasted = paste(before).document.starts()
        assertEquals(listOf(800), pasted["title"], "it starts when the copied one does")
        assertEquals(listOf(1_100), pasted["body"])
    }

    @Test
    fun `a chart over several steps takes over a wait only when that makes no loop on a later step`() {
        val simple = deck(chart("source", overTwoSteps()), box("leader", enter()), chart("title", enter("in", after = "leader")))
        assertEquals(listOf(300), paste(simple).document.starts(1)["title"])

        // On step 2 the leader waits for the title, so the title can not wait for the leader there.
        val turned = deck(
            chart("source", overTwoSteps()),
            box("leader", enter(), pulse(after = "title#turn", beat = 2)),
            chart("title", enter("in", after = "leader"), turn(beat = 2)),
        )
        assertEquals(mapOf("title" to listOf(0), "leader" to listOf(100)), turned.starts(2).filterKeys { it != "source" })
        val pasted = paste(turned).document
        assertEquals(mapOf("title" to listOf(0, 300), "leader" to listOf(400)), pasted.starts(2).filterKeys { it != "source" })
        assertEquals(listOf(0), pasted.starts(1)["title"], "without the wait it starts with its step")
    }

    @Test
    fun `a chart over several steps that waited for a replaced animation makes no loop on a later step`() {
        val before = deck(
            box("source", enter(durationMs = 800)),
            box("title", enter("in"), turn(beat = 2, after = "body")),
            // On step 2 the title waits for the pulse, and the pulse for the second bar.
            chart("body", overTwoSteps(after = "title#in"), pulse(beat = 2)),
        )
        val stepTwo = mapOf("title" to listOf(500), "body" to listOf(0, 300))
        assertEquals(stepTwo, before.starts(2))
        val pasted = paste(before).document
        assertEquals(listOf(800), pasted.starts(1)["body"])
        assertEquals(stepTwo, pasted.starts(2))
    }
}
