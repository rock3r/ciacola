package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The chart inspector writes the chart type on the base at beat 0 and as a change on later beats. */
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
}
