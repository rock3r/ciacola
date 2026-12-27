package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The chart inspector writes the chart type on the base at beat 0 and as a change on later beats. */
@OptIn(ExperimentalTestApi::class)
class ChartInspectorTest {

    @Test
    fun `chart type edits the base on beat 0 and a change build on later beats`() {
        val chart = ChartPayload(categories = listOf("A", "B"), series = listOf(ChartSeries("s", listOf(1.0, 2.0))))
        val doc = DeckDocument(
            id = "charts",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(NodeSpec(id = "c", chart = chart)))),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        fun node() = store.document.slides.first().nodes.first()

        c.selectLocation("s1", 0)
        c.selectNode("c")
        assertTrue(c.setChartType(ChartType.Line))
        assertEquals(ChartType.Line, node().chart?.type)
        assertEquals(chart.series, node().chart?.series, "only the type changes")

        c.selectLocation("s1", 1)
        c.selectNode("c")
        c.editAllBuilds = false // This build, chosen explicitly.
        assertTrue(c.setChartType(ChartType.StackedBar))
        assertEquals(ChartType.Line, node().chart?.type, "beat 1 must not rewrite the base")
        assertTrue(node().builds.filterIsInstance<Build.Change>().single { it.beat == 1 }.set.containsKey("chart"))
        assertEquals(ChartType.StackedBar, JsonMergePatch.resolveNodeAtBeat(node(), 1).chart?.type)
    }

    @Test
    fun `picking the type a chart already shows adds nothing to a later build`() {
        fun chart(id: String, type: ChartType) =
            NodeSpec(id = id, chart = ChartPayload(type = type, categories = listOf("A"), series = listOf(ChartSeries("s", listOf(1.0)))))
        val doc = DeckDocument(
            id = "charts",
            slides = listOf(
                SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(chart("c", ChartType.Line), chart("d", ChartType.Bar))),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNode("c")
        c.editAllBuilds = false
        assertFalse(c.setChartType(ChartType.Line))
        assertEquals(doc, store.document)
        assertFalse(store.canUndo)

        // With another type selected too, the pick still reaches the chart that differs, and only that one.
        c.selectNodes(setOf("c", "d"), primaryId = "c")
        c.editAllBuilds = false
        assertTrue(c.setChartType(ChartType.Line))
        val (first, second) = store.document.slides.single().nodes
        assertEquals(emptyList(), first.builds)
        assertEquals(ChartType.Line, JsonMergePatch.resolveNodeAtBeat(second, 1).chart?.type)
        assertEquals(ChartType.Bar, second.chart?.type)
    }

    /** A chart that brings in a bar on steps 1, 2 and 3 and pulses on step 3, with a hand-set start on steps 1 and 3. */
    private fun chartOverSteps(): DeckDocument {
        val chart = NodeSpec(
            id = "c",
            chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("s", listOf(1.0, 2.0, 3.0)))),
            builds = listOf(
                Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, perBeat = true, durationMs = 300),
                Build.Emphasis(beat = 3, effect = "pulse", durationMs = 300),
            ),
        )
        fun start(delayMs: Int) = BeatSpec(stagger = Stagger(manual = mapOf("c" to delayMs)))
        return DeckDocument(
            id = "charts",
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), start(200), BeatSpec(), start(350)), nodes = listOf(chart))),
        )
    }

    @Test
    fun `another type does not give the start of a bar to the next animation`() {
        val before = chartOverSteps()
        val store = DeckDocumentStore(before, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        fun startsOn(step: Int) = SegmentPlanner.planSegment(store.document, "s1", step).tracks.map { it.buildIndex to it.startMs }
        assertEquals(0 to 350, startsOn(3).first(), "the start moves the last bar")
        c.selectLocation("s1", 0)
        c.selectNode("c")

        // Stacked bars come in on the same steps, so every start stays.
        assertTrue(c.setChartType(ChartType.StackedBar))
        assertEquals(before.slides.single().beats, store.document.slides.single().beats)

        // A line of one series comes in whole on step 1, so only the pulse is left on step 3.
        assertTrue(c.setChartType(ChartType.Line))
        assertEquals(listOf<Pair<Int?, Int>>(0 to 200), startsOn(1))
        assertEquals(listOf<Pair<Int?, Int>>(1 to 0), startsOn(3))

        store.undo()
        store.undo()
        assertEquals(before, store.document, "each pick is one undo step")
    }

    /** A bar chart and a line chart with [secondCategories] categories, both selected with a text, the bar chart first. */
    private fun ComposeUiTest.showCharts(secondCategories: Int): DeckDocumentStore {
        fun chart(id: String, type: ChartType, categories: Int) = NodeSpec(
            id = id,
            chart = ChartPayload(type = type, categories = List(categories) { "C$it" }, series = listOf(ChartSeries("s", List(categories) { 1.0 }))),
        )
        val text = NodeSpec(id = "text", text = TextPayload(value = RichTextValue.Plain("Label")))
        val nodes = listOf(chart("c", ChartType.Bar, categories = 2), chart("d", ChartType.Line, secondCategories), text)
        val store = DeckDocumentStore(DeckDocument(id = "charts", slides = listOf(SlideSpec(id = "s1", nodes = nodes))), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("c", "d", "text"), primaryId = "c")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c) }
            }
        }
        waitForIdle()
        return store
    }

    @Test
    fun `different types show Mixed and a pick reaches every chart`() = runComposeUiTest {
        val store = showCharts(secondCategories = 2)
        val before = store.document
        assertPickerShows("ciacola-chart-type", "Mixed")
        pick("ciacola-chart-type", "Area")
        val nodes = store.document.slides.single().nodes
        assertEquals(listOf(ChartType.Area, ChartType.Area, null), nodes.map { it.chart?.type })
        assertEquals(before.slides.single().nodes.last(), nodes.last(), "the text is no chart")
        runOnIdle { store.undo() }
        assertEquals(before, store.document, "one undo step")
    }

    @Test
    fun `the summary of charts of different sizes gives no size`() = runComposeUiTest {
        showCharts(secondCategories = 3)
        onNodeWithTag("ciacola-chart-summary").assertTextEquals("Mixed sizes")
    }

    @Test
    fun `the summary of charts of the same size gives their size`() = runComposeUiTest {
        showCharts(secondCategories = 2)
        onNodeWithTag("ciacola-chart-summary").assertTextEquals("1 series × 2 categories")
    }
}
