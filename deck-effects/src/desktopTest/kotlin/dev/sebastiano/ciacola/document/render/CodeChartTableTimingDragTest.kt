package dev.sebastiano.ciacola.document.render

import dev.bnorm.storyboard.Storyboard
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.render.BuildTimingDragNodeRecompositionTest.Counted
import dev.sebastiano.ciacola.inspector.StageInspectionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Code blocks, charts and tables read the times of their own builds from the plan of the segment on
 * stage. At rest that plan is empty, so a drag on a Timeline or transition bar must not recompose
 * them. An edit that changes what they show must still reach the stage at once.
 */
class CodeChartTableTimingDragTest {

    private val code = NodeSpec(
        id = "code",
        frame = FrameSpec(100.0, 450.0, 500.0, 300.0),
        code = CodePayload(value = "val a = 1\nval b = 2", language = "kotlin"),
        builds = listOf(
            Build.Change(beat = 1, set = buildJsonObject { putJsonObject("code") { put("value", "val a = 1\nval c = 3\nval b = 2") } }, durationMs = 600),
        ),
    )

    private val chart = NodeSpec(
        id = "chart",
        frame = FrameSpec(700.0, 450.0, 500.0, 300.0),
        chart = ChartPayload(
            categories = listOf("One", "Two"),
            series = listOf(ChartSeries("Red", listOf(3.0, 5.0)), ChartSeries("Blue", listOf(4.0, 2.0))),
        ),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series, durationMs = 300)),
    )

    private val table = NodeSpec(
        id = "table",
        frame = FrameSpec(1300.0, 450.0, 500.0, 300.0),
        table = TablePayload(rows = listOf(listOf("Name", "Size"), listOf("A", "1"), listOf("B", "2")), headerRows = 3),
        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Row, durationMs = 300)),
    )

    private val targets = listOf(code, chart, table)

    private fun text(id: String, y: Double, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = FrameSpec(400.0, y, 800.0, 100.0), text = TextPayload(value = RichTextValue.Plain("Text $id")), builds = builds)

    /** A slide with [nodes] and three steps. [startMs] moves the start of one node's build on step 1. */
    private fun doc(nodes: List<NodeSpec>, startMs: Pair<String, Int>? = null) = DeckDocument(
        id = "drag-data-nodes",
        title = "Drag data nodes",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = List(3) { b -> if (b == 1 && startMs != null) BeatSpec(stagger = Stagger(manual = mapOf(startMs))) else BeatSpec() },
                nodes = nodes,
            ),
        ),
    )

    /** The code block, chart and table, with a line that enters on step 1 and whose bar is dragged. */
    private fun allNodes(lineStartMs: Int? = null): DeckDocument {
        val line = text("line", 850.0, listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 300)))
        return doc(listOf(text("title", 100.0)) + targets + line, lineStartMs?.let { "line" to it })
    }

    private fun transitionOf(type: TransitionType, delayMs: Int?) = TransitionSpec(type = type, delayMs = delayMs, durationMs = 500)

    /** [this] with a transition to a second slide. */
    private fun DeckDocument.beforeNext(delayMs: Int? = null, type: TransitionType = TransitionType.Dissolve): DeckDocument =
        copy(slides = slides.map { it.copy(transition = transitionOf(type, delayMs)) } + SlideSpec(id = "next", nodes = listOf(text("other", 100.0))))

    /** [this] after an intro slide whose transition leads into the first slide of [this]. */
    private fun DeckDocument.afterIntro(delayMs: Int? = null, type: TransitionType = TransitionType.Dissolve): DeckDocument =
        copy(slides = listOf(SlideSpec(id = "intro", nodes = listOf(text("title", 300.0)), transition = transitionOf(type, delayMs))) + slides)

    private fun DeckDocument.withNode(node: NodeSpec): DeckDocument =
        copy(slides = slides.map { s -> s.copy(nodes = s.nodes.map { if (it.id == node.id) node else it }) })

    private fun Map<String, Int>.nodes(): Set<String> = keys.filterTo(HashSet()) { it.startsWith("node:") }

    private fun fresh(document: DeckDocument, index: Storyboard.Index = Storyboard.Index(0, 0)) =
        DocumentStageHarness(initialDocument = document, initialIndex = index, inspectionRegistry = StageInspectionRegistry())

    private fun DeckDocument.stepMs(): Int = SegmentPlanner.planSegment(this, "s0", beat = 1).segmentMs

    @Test
    fun `at rest moving a build or transition start recomposes no code, chart or table`() {
        val steps = 1..DRAG_MOVES
        val drags = buildMap<String, Triple<Int, DeckDocument, List<DeckDocument>>> {
            put("build", Triple(0, allNodes(), steps.map { allNodes(lineStartMs = it * 25) }))
            for (type in listOf(TransitionType.Dissolve, TransitionType.MagicMove)) {
                put("$type out", Triple(0, allNodes().beforeNext(type = type), steps.map { allNodes().beforeNext(it * 25, type) }))
                put("$type in", Triple(1, allNodes().afterIntro(type = type), steps.map { allNodes().afterIntro(it * 25, type) }))
            }
        }
        for ((name, drag) in drags) {
            val (scene, initial, moves) = drag
            for (beat in listOf(0, 2)) {
                val index = Storyboard.Index(scene, beat)
                Counted(initial, index).use { stage ->
                    for (node in targets) assertTrue((stage.counts["node:${node.id}"] ?: 0) > 0, "the stage composes ${node.id}: ${stage.counts}")
                    val recomposed = stage.drag(moves)

                    assertEquals(emptySet<String>(), recomposed.nodes(), "$name at beat $beat recomposes no node: $recomposed")
                    val expected = fresh(moves.last(), index).use { it.settle(4) }
                    assertFramesEqual(expected, stage.harness.settle(2), "$name at beat $beat: the stage draws the new document")
                }
            }
        }
    }

    /** The beat holds the new start, so the node's own spec does not change: only the plan tells it. */
    @Test
    fun `mid step the stage draws a chart's or table's moved start at once`() {
        for (node in listOf(chart, table)) {
            val initial = doc(listOf(node))
            val moved = doc(listOf(node), startMs = node.id to 100)
            Counted(initial, Storyboard.Index(0, 0)).use { stage ->
                val h = stage.harness
                val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
                val before = h.seekSegment(from, fraction = 0.5f, rebuildScene = false)
                stage.drag(listOf(moved))
                val after = h.renderCurrent()
                assertTrue(diffFrames(before, after).differingPixels > 0, "${node.id}: the later start shows at once")

                // The playhead stays at the same time in a step that is now longer.
                val expected = fresh(moved).use { it.seekSegment(from, fraction = initial.stepMs() * 0.5f / moved.stepMs()) }
                assertFramesEqual(expected, after, "${node.id}: the stage draws the new timing")
            }
        }
    }

    /**
     * Compose fixes the length of a running code morph when it starts, so this checks only that the
     * new times reach the code block, and that the next seek with a new scene draws them.
     */
    @Test
    fun `mid step a code block gets its moved start`() {
        val moved = doc(listOf(code), startMs = "code" to 100)
        Counted(doc(listOf(code)), Storyboard.Index(0, 0)).use { stage ->
            val h = stage.harness
            val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
            h.seekSegment(from, fraction = 0.5f, rebuildScene = false)
            val recomposed = stage.drag(listOf(moved))

            assertEquals(setOf("node:code"), recomposed.nodes(), "the code block composes with the new plan: $recomposed")
            val expected = fresh(moved).use { it.seekSegment(from, fraction = 0.5f) }
            assertFramesEqual(expected, h.seekSegment(from, fraction = 0.5f), "the stage draws the new timing")
        }
    }

    @Test
    fun `a start moved at rest shows when the step plays`() {
        for (node in targets) {
            val moved = doc(listOf(node), startMs = node.id to 200)
            Counted(doc(listOf(node)), Storyboard.Index(0, 0)).use { stage ->
                val h = stage.harness
                assertEquals(emptySet<String>(), stage.drag(listOf(moved)).nodes(), "${node.id} skips the edit at rest")
                val from = h.onUiThread { h.valueStateIndex(sceneIndex = 0, frameIndex = 0) }
                for (fraction in listOf(0.1f, 0.5f, 0.9f)) {
                    val expected = fresh(moved).use { it.seekSegment(from, fraction, rebuildScene = false) }
                    assertFramesEqual(expected, h.seekSegment(from, fraction, rebuildScene = false), "${node.id} at $fraction of the step")
                }
                val rest = Storyboard.Index(0, 2)
                assertFramesEqual(fresh(moved, rest).use { it.settle(4) }, h.jumpAndSettle(rest), "${node.id} on a later step")
            }
        }
    }

    @Test
    fun `a slide transition start moved at rest shows when the transition plays`() {
        val index = Storyboard.Index(0, 2)
        val moved = allNodes().beforeNext(delayMs = 200)
        Counted(allNodes().beforeNext(), index).use { stage ->
            val h = stage.harness
            assertEquals(emptySet<String>(), stage.drag(listOf(moved)).nodes(), "no node composes at rest")
            val from = h.onUiThread { h.crossFromStateIndex(0) }
            for (fraction in listOf(0.2f, 0.6f)) {
                val expected = fresh(moved, index).use { it.seekSegment(from, fraction, rebuildScene = false) }
                assertFramesEqual(expected, h.seekSegment(from, fraction, rebuildScene = false), "at $fraction of the transition")
            }
        }
    }

    @Test
    fun `new content still shows after a start moved`() {
        val index = Storyboard.Index(0, 0)
        // Without builds, so the new content shows on the first step.
        val still = targets.map { it.copy(builds = emptyList()) }
        val edits = listOf(
            still[0].copy(code = CodePayload(value = "val z = 26", language = "kotlin")),
            still[1].copy(chart = still[1].chart!!.copy(series = listOf(ChartSeries("Red", listOf(1.0, 9.0))))),
            still[2].copy(table = TablePayload(rows = listOf(listOf("New", "Cells"), listOf("C", "3")))),
        )
        val initial = still.fold(allNodes()) { d, node -> d.withNode(node) }
        val moved = still.fold(allNodes(lineStartMs = 100)) { d, node -> d.withNode(node) }
        for (edit in edits) {
            Counted(initial, index).use { stage ->
                stage.drag(listOf(moved))
                val before = stage.harness.settle(2)
                val edited = moved.withNode(edit)
                val recomposed = stage.drag(listOf(edited))

                assertEquals(setOf("node:${edit.id}"), recomposed.nodes(), "only the edited node: $recomposed")
                val after = stage.harness.settle(2)
                assertTrue(diffFrames(before, after).differingPixels > 0, "${edit.id}: the new content shows")
                assertFramesEqual(fresh(edited, index).use { it.settle(4) }, after, "${edit.id}: the stage draws the new content")
            }
        }
    }

    @Test
    fun `a new theme still shows after a start moved`() {
        val index = Storyboard.Index(0, 2)
        val moved = allNodes(lineStartMs = 100)
        val rethemed = moved.copy(themes = mapOf("dark" to DeckThemeSpec(preset = "stageLight")))
        Counted(allNodes(), index).use { stage ->
            stage.drag(listOf(moved))
            val recomposed = stage.drag(listOf(rethemed))

            for (node in targets) assertTrue("node:${node.id}" in recomposed, "${node.id} composes with the new theme: $recomposed")
            assertFramesEqual(fresh(rethemed, index).use { it.settle(4) }, stage.harness.settle(2), "the stage draws the new theme")
        }
    }

    private companion object {
        const val DRAG_MOVES = 4
    }
}
