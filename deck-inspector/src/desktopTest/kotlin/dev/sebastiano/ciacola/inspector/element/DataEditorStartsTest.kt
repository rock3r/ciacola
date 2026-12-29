package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartSeries
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.Stagger
import dev.sebastiano.ciacola.document.TablePayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An animation can bring in one row or one bar on each step. With less data it ends on an earlier step, and
 * the start that a person set there by hand must not go to the next animation of the element.
 */
class DataEditorStartsTest {
    /** [node] comes in on steps 1, 2 and 3 by [by] and pulses on step 3, with a hand-set start on steps 1 and 3. */
    private fun storeWith(node: NodeSpec, by: DeliveryBy): DeckDocumentStore {
        val builds = listOf(
            Build.Enter(beat = 1, effect = "dissolve", by = by, perBeat = true, durationMs = 300),
            Build.Emphasis(beat = 3, effect = "pulse", durationMs = 300),
        )
        fun start(delayMs: Int) = BeatSpec(stagger = Stagger(manual = mapOf(node.id to delayMs)))
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), start(200), BeatSpec(), start(350)), nodes = listOf(node.copy(builds = builds)))
        return DeckDocumentStore(DeckDocument(id = "starts", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
    }

    private fun DeckDocumentStore.startsOn(step: Int) =
        SegmentPlanner.planSegment(document, "s1", step).tracks.map { it.buildIndex to it.startMs }

    private fun checkAfter(store: DeckDocumentStore, edit: DocumentElementInspectorController.(NodeEditTarget) -> Boolean) {
        assertEquals(0 to 350, store.startsOn(3).first(), "the start moves the last piece")
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode("e")
        assertTrue(controller.edit(assertNotNull(controller.nodeEditTarget(listOf("e")))))
        assertEquals(listOf<Pair<Int?, Int>>(0 to 200), store.startsOn(1), "the first piece keeps its start")
        assertEquals(listOf<Pair<Int?, Int>>(1 to 0), store.startsOn(3), "the pulse does not take the start of the last piece")
    }

    @Test
    fun `a deleted table row does not give its start to the next animation`() {
        val table = TablePayload(rows = listOf(listOf("a"), listOf("b"), listOf("c")), headerRows = 0)
        checkAfter(storeWith(NodeSpec(id = "e", table = table), DeliveryBy.Row)) { at ->
            editTableData("Delete table row", at) { it.withRowDeleted(2) }
        }
    }

    @Test
    fun `a deleted chart category does not give its start to the next animation`() {
        val chart = ChartPayload(categories = listOf("A", "B", "C"), series = listOf(ChartSeries("s", listOf(1.0, 2.0, 3.0))))
        checkAfter(storeWith(NodeSpec(id = "e", chart = chart), DeliveryBy.Set)) { at ->
            editChartData("Delete chart category", at, ChartEdit(rows = { it.withCategoryDeleted(2) }))
        }
    }
}
