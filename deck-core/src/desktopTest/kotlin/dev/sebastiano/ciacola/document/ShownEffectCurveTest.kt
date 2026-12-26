package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The curve that the plan names for a build without a curve: the one that the effect plays. */
class ShownEffectCurveTest {

    private val growAway = Curve.Preset("keynote.zoomBigExit")
    private val box = NodeSpec(id = "n", frame = FrameSpec(0.0, 0.0, 300.0, 200.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
    private val text = box.copy(shape = null, text = TextPayload(value = RichTextValue.Plain("one two")))
    private val chart = box.copy(
        shape = null,
        chart = ChartPayload(categories = listOf("A", "B"), series = listOf(ChartSeries("x", listOf(1.0, 2.0)), ChartSeries("y", listOf(2.0, 3.0)))),
    )
    private val table = box.copy(shape = null, table = TablePayload(rows = listOf(listOf("a", "b"), listOf("c", "d"))))
    private val group = box.copy(shape = null, stack = ContainerPayload(children = listOf(box.copy(id = "c1"), box.copy(id = "c2"))))

    private fun track(node: NodeSpec, build: Build): TrackPlan {
        val deck = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node.copy(builds = listOf(build))))))
        val track = SegmentPlanner.planSegment(deck, "s", beat = 1).tracks.single { it.nodeId == "n" }
        assertTrue(track.useEffectDefaultCurve, "the effect keeps its own curve")
        return track
    }

    private fun zoomOut(toScale: JsonPrimitive?, by: DeliveryBy = DeliveryBy.Whole) =
        Build.Exit(beat = 1, effect = "zoom", by = by, args = listOfNotNull(toScale?.let { "toScale" to it }).toMap())

    @Test
    fun `content effects show Linear`() {
        for (effect in listOf("trace", "sparkle", "shimmer")) assertEquals(Curve.Linear, track(box, Build.Enter(beat = 1, effect = effect)).curve, effect)
        assertEquals(Curve.Linear, track(text, Build.Emphasis(beat = 1, effect = "sheen")).curve)
        val lens = box.copy(shape = null, loupe = LoupePayload(target = "other", mode = LoupeModes.GLASS))
        assertEquals(Curve.Linear, track(lens, Build.Enter(beat = 1, effect = "emerge")).curve)
        assertEquals(Curve.Linear, track(lens, Build.Exit(beat = 1, effect = "melt")).curve)
    }

    @Test
    fun `a zoom exit that grows away shows its own curve`() {
        assertEquals(growAway, track(box, zoomOut(JsonPrimitive(3))).curve)
        assertEquals(growAway, track(box, zoomOut(JsonPrimitive("2.5"))).curve)
        assertEquals(growAway, track(group, zoomOut(JsonPrimitive(3.0), by = DeliveryBy.Child)).curve)
        assertEquals(growAway, track(table, zoomOut(JsonPrimitive(3.0), by = DeliveryBy.Row)).curve)
    }

    @Test
    fun `other zooms keep the curve they had`() {
        for (scale in listOf(null, JsonPrimitive(0.5), JsonPrimitive(1.5), JsonPrimitive("big"))) {
            assertEquals(Curve.EaseIn, track(box, zoomOut(scale)).curve, "to $scale")
        }
        assertEquals(Curve.EaseOut, track(box, Build.Enter(beat = 1, effect = "zoom", args = mapOf("toScale" to JsonPrimitive(3)))).curve)
    }

    /** These pieces play the curve of their slots, so another curve in the plan would change how they move. */
    @Test
    fun `text and chart pieces keep the curve that they play`() {
        for (track in listOf(track(text, zoomOut(JsonPrimitive(3), DeliveryBy.Word)), track(chart, zoomOut(JsonPrimitive(3), DeliveryBy.Series)))) {
            assertEquals(Curve.EaseIn, track.curve)
            assertEquals(setOf(Curve.EaseIn), assertNotNull(track.pieces).slots.map { it.curve }.toSet())
        }
    }
}
