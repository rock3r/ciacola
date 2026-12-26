package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A pie has no axes, so a build of its wedges starts with the first wedge. */
class PieDeliveryTest {

    private val pie = ChartPayload(
        type = ChartType.Pie,
        categories = listOf("A", "B", "C"),
        series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0))),
    )

    private val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Set, durationMs = 500)
    private val exit = Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Set, durationMs = 500)

    private fun deck(vararg builds: Build, chart: ChartPayload = pie, beats: Int = 4, others: List<NodeSpec> = emptyList()) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "pies",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(beats) { BeatSpec() },
                nodes = listOf(NodeSpec(id = "c", frame = FrameSpec(0.0, 0.0, 800.0, 450.0), chart = chart, builds = builds.toList())) + others,
            ),
        ),
    )

    private fun changeTo(type: String) = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("chart") { put("type", type) } })

    /** The pieces that play on [beat], with their start times. */
    private fun DeckDocument.slots(beat: Int = 1, reducedMotion: Boolean = false) =
        SegmentPlanner.planSegment(this, "s", beat, reducedMotion = reducedMotion).tracks.single { it.nodeId == "c" && it.pieces != null }.pieces!!.slots
            .map { it.address to it.startMs }

    private fun DeckDocument.lengthMs(beat: Int = 1) = SegmentPlanner.planSegment(this, "s", beat).segmentMs

    private fun DeckDocument.pieceIssues() =
        DeckDocumentCodec.validate(this).map { it.code }.filter { code -> listOf("BUILD_", "CHART_", "STAGGER_").any { code.startsWith(it) } }

    @Test
    fun `the first wedge starts at once`() {
        val wedges = listOf("c0" to 0, "c1" to 500, "c2" to 1000)
        assertEquals(wedges, deck(enter).slots())
        assertEquals(1500, deck(enter).lengthMs(), "the build has no time for axes")
        assertEquals(wedges, deck(enter.copy(by = DeliveryBy.ElementInSet)).slots())
        assertEquals(listOf("c2" to 0, "c1" to 500, "c0" to 1000), deck(enter.copy(stagger = Stagger(reverse = true))).slots())
    }

    @Test
    fun `an exit ends with the last wedge`() {
        assertEquals(listOf("c2" to 0, "c1" to 500, "c0" to 1000), deck(exit).slots())
        assertEquals(1500, deck(exit).lengthMs())
    }

    @Test
    fun `a stagger counts the wedges only`() {
        assertEquals(listOf("c0" to 0, "c1" to 100, "c2" to 200), deck(enter.copy(stagger = Stagger(ms = 100))).slots())
        assertEquals(listOf("c0" to 0, "c1" to 200, "c2" to 400), deck(enter.copy(stagger = Stagger(totalMs = 400))).slots())
    }

    @Test
    fun `perBeat brings one wedge on each beat`() {
        val d = deck(enter.copy(perBeat = true))
        for (beat in 1..3) assertEquals(listOf("c${beat - 1}" to 0), d.slots(beat), "beat $beat")
        assertEquals(500, d.lengthMs(1), "the first beat is as long as the others")
        assertEquals(listOf("c0" to 0), d.slots(1, reducedMotion = true))
        assertEquals(emptyList(), d.pieceIssues())
    }

    @Test
    fun `a saved delay for the axes of a pie stays valid and does nothing`() {
        val text = """
            {
              "format": 1, "id": "pies", "title": "Pies",
              "slides": [{
                "id": "s", "beats": [{}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 400, "h": 300 },
                  "chart": { "type": "pie", "categories": ["A", "B", "C"], "series": [{ "name": "x", "values": [1, 2, 3] }] },
                  "builds": [{
                    "kind": "enter", "beat": 1, "effect": "dissolve", "by": "set", "durationMs": 500,
                    "stagger": { "manual": { "axes": 5000, "c1": 50 } }
                  }]
                }]
              }]
            }
        """.trimIndent()
        val d = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document
        assertEquals(emptyList(), d.pieceIssues())
        assertEquals(listOf("c0" to 0, "c1" to 50, "c2" to 1000), d.slots())
        assertEquals(1500, d.lengthMs())
    }

    @Test
    fun `the chart type at the start of the build decides`() {
        val becomesPie = deck(changeTo("pie"), enter.copy(beat = 2), chart = pie.copy(type = ChartType.Bar))
        assertEquals(listOf("c0", "c1", "c2"), becomesPie.slots(2).map { it.first })
        val becomesBars = deck(changeTo("bar"), enter.copy(beat = 2))
        assertEquals(listOf("axes", "c0", "c1", "c2"), becomesBars.slots(2).map { it.first })
        // On one step, the change comes first and then the wedges leave.
        val leaves = deck(changeTo("pie"), exit, chart = pie.copy(type = ChartType.Bar))
        assertEquals(listOf("c2", "c1", "c0"), leaves.slots().map { it.first })
    }

    @Test
    fun `an element after the pie starts when the last wedge is there`() {
        val next = NodeSpec(
            id = "next",
            frame = FrameSpec(0.0, 0.0, 50.0, 50.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Enter(beat = 1, effect = "dissolve", after = "c#wedges", durationMs = 300)),
        )
        val plan = SegmentPlanner.planSegment(deck(enter.copy(id = "wedges"), others = listOf(next)), "s", 1)
        assertEquals(1500, plan.tracks.single { it.nodeId == "next" }.startMs)
    }
}
