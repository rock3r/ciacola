package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Chart delivery units: the pieces, their schedule, `perBeat` steps and lint (#71). */
class ChartDeliveryTest {

    private val bars = ChartPayload(
        type = ChartType.Bar,
        categories = listOf("A", "B", "C"),
        series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(4.0, Double.NaN, 6.0))),
    )

    private fun deck(chart: ChartPayload, build: Build, beats: Int = 2) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "charts",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = List(beats) { BeatSpec() },
                nodes = listOf(NodeSpec(id = "c", frame = FrameSpec(0.0, 0.0, 800.0, 450.0), chart = chart, builds = listOf(build))),
            ),
        ),
    )

    private fun slots(d: DeckDocument, beat: Int = 1, reducedMotion: Boolean = false) =
        SegmentPlanner.planSegment(d, "s", beat, reducedMotion = reducedMotion).tracks.single { it.nodeId == "c" }.pieces?.slots
            ?.map { it.address to it.startMs }

    private fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }

    @Test
    fun `units split a chart into series, sets and values in Keynote's order`() {
        assertEquals(listOf("s0", "s1"), ChartDelivery.dataPieces(bars, DeliveryBy.Series))
        assertEquals(listOf("c0", "c1", "c2"), ChartDelivery.dataPieces(bars, DeliveryBy.Set))
        // A missing value has no piece.
        assertEquals(listOf("s0c0", "s0c1", "s0c2", "s1c0", "s1c2"), ChartDelivery.dataPieces(bars, DeliveryBy.ElementInSeries))
        assertEquals(listOf("s0c0", "s1c0", "s0c1", "s0c2", "s1c2"), ChartDelivery.dataPieces(bars, DeliveryBy.ElementInSet))
        // Lines split by series only; a pie splits by wedge, and `series` keeps it whole.
        assertEquals(listOf("s0", "s1"), ChartDelivery.dataPieces(bars.copy(type = ChartType.Line), DeliveryBy.ElementInSet))
        val pie = bars.copy(type = ChartType.Pie)
        assertEquals(listOf("c0", "c1", "c2"), ChartDelivery.dataPieces(pie, DeliveryBy.ElementInSeries))
        assertEquals(emptyList(), ChartDelivery.dataPieces(pie, DeliveryBy.Series))
    }

    @Test
    fun `pieces follow one another after the axes unless a stagger spreads them`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series, durationMs = 500)
        assertEquals(listOf("axes" to 0, "s0" to 500, "s1" to 1000), slots(deck(bars, enter)))
        assertEquals(listOf("axes" to 0, "s0" to 100, "s1" to 200), slots(deck(bars, enter.copy(stagger = Stagger(ms = 100)))))
        assertEquals(listOf("axes" to 0, "s1" to 500, "s0" to 1000), slots(deck(bars, enter.copy(stagger = Stagger(reverse = true)))))
        val exit = Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Set, durationMs = 500)
        assertEquals(listOf("c2" to 0, "c1" to 500, "c0" to 1000, "axes" to 1500), slots(deck(bars, exit)))
        // An effect that paints the whole node keeps the chart whole.
        assertEquals(null, slots(deck(bars, enter.copy(effect = "sparkle"))))
    }

    @Test
    fun `perBeat delivers one piece per beat and the rest on the last beat`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.ElementInSet, perBeat = true, durationMs = 400)
        val roomy = deck(bars, enter, beats = 7)
        assertEquals(listOf("axes" to 0, "s0c0" to 400), slots(roomy, 1))
        assertEquals(listOf("s1c0" to 0), slots(roomy, 2))
        assertEquals(listOf("s1c2" to 0), slots(roomy, 5))
        assertTrue(SegmentPlanner.planSegment(roomy, "s", 6).tracks.none { it.nodeId == "c" })
        val tight = deck(bars, enter, beats = 3)
        assertEquals(listOf("s1c0" to 0, "s0c1" to 400, "s0c2" to 800, "s1c2" to 1200), slots(tight, 2))
        // Reduced motion fades each beat's pieces in together.
        assertEquals(listOf("s1c0" to 0), slots(roomy, 2, reducedMotion = true))
        assertTrue("BUILD_PER_BEAT_BEATS" in codes(tight))
        assertTrue("BUILD_PER_BEAT_BEATS" !in codes(roomy))
    }

    @Test
    fun `lint names units that cannot split the node as asked`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series)
        assertTrue(codes(deck(bars, enter)).none { it.startsWith("BUILD_") || it.startsWith("CHART_") || it.startsWith("STAGGER_") })
        assertTrue("STAGGER_REVERSE_NO_SPREAD" !in codes(deck(bars, enter.copy(stagger = Stagger(reverse = true)))))
        assertTrue("CHART_BY_COARSENED" in codes(deck(bars.copy(type = ChartType.Area), enter.copy(by = DeliveryBy.ElementInSet))))
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(deck(bars.copy(type = ChartType.Pie), enter)))
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(deck(bars, Build.Emphasis(beat = 1, effect = "jiggle", by = DeliveryBy.Series))))
        assertTrue("BUILD_PER_BEAT_UNSUPPORTED" in codes(deck(bars, enter.copy(by = DeliveryBy.Whole, perBeat = true))))
        val text = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "t",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("hi")), builds = listOf(enter))),
                ),
            ),
        )
        assertTrue("BUILD_BY_UNSUPPORTED" in codes(text))
    }

    @Test
    fun `a malformed chart patch before a perBeat build is a load error`() {
        val text = """
            {
              "format": 1, "id": "bad", "title": "Bad",
              "slides": [{
                "id": "s", "beats": [{}, {}, {}, {}],
                "nodes": [{
                  "id": "c", "frame": { "x": 0, "y": 0, "w": 400, "h": 300 },
                  "chart": { "categories": ["A"], "series": [{ "name": "x", "values": [1] }, { "name": "y", "values": [2] }] },
                  "builds": [
                    { "kind": "change", "beat": 1, "set": { "chart": { "type": "invalid" } } },
                    { "kind": "enter", "beat": 2, "effect": "dissolve", "by": "series", "perBeat": true }
                  ]
                }]
              }]
            }
        """.trimIndent()
        val decoded = DeckDocumentCodec.decode(text)
        val issues = (decoded as? DeckDecodeResult.Failure)?.errors.orEmpty()
        assertTrue(issues.any { it.code == "SET_INVALID_PATCH" }, "$decoded")
        // The same deck held in memory (as while it is edited) validates without throwing.
        val badChange = Build.Change(
            beat = 1,
            set = kotlinx.serialization.json.buildJsonObject {
                put("chart", kotlinx.serialization.json.buildJsonObject { put("type", kotlinx.serialization.json.JsonPrimitive("invalid")) })
            },
        )
        val chart = ChartPayload(categories = listOf("A"), series = listOf(ChartSeries("x", listOf(1.0)), ChartSeries("y", listOf(2.0))))
        val doc = deck(chart, Build.Enter(beat = 2, effect = "dissolve", by = DeliveryBy.Series, perBeat = true), beats = 4).let { d ->
            d.copy(slides = d.slides.map { slide -> slide.copy(nodes = slide.nodes.map { it.copy(builds = listOf(badChange) + it.builds) }) })
        }
        assertTrue(DeckDocumentCodec.validate(doc).any { it.code == "SET_INVALID_PATCH" })
    }

    /** A change on beat 1 that sets the chart's series to [series] (name to values). */
    private fun setSeries(vararg series: Pair<String, List<Double>>, type: String? = null) = Build.Change(
        beat = 1,
        set = kotlinx.serialization.json.buildJsonObject {
            put(
                "chart",
                kotlinx.serialization.json.buildJsonObject {
                    type?.let { put("type", kotlinx.serialization.json.JsonPrimitive(it)) }
                    put(
                        "series",
                        kotlinx.serialization.json.buildJsonArray {
                            for ((name, values) in series) {
                                add(
                                    kotlinx.serialization.json.buildJsonObject {
                                        put("name", kotlinx.serialization.json.JsonPrimitive(name))
                                        put("values", kotlinx.serialization.json.buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
                                    },
                                )
                            }
                        },
                    )
                },
            )
        },
    )

    private fun deck(chart: ChartPayload, builds: List<Build>, beats: Int = 2) = deck(chart, builds.first(), beats).let { d ->
        d.copy(slides = d.slides.map { slide -> slide.copy(nodes = slide.nodes.map { it.copy(builds = builds) }) })
    }

    private fun slotsOf(d: DeckDocument, buildIndex: Int, beat: Int = 1) =
        SegmentPlanner.planSegment(d, "s", beat).tracks.single { it.nodeId == "c" && it.buildIndex == buildIndex }.pieces?.slots?.map { it.address }

    @Test
    fun `pieces are those of the chart when the build starts`() {
        // Charts that went through JSON hold finite values only.
        val finite = bars.copy(series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(4.0, 5.0, 6.0))))
        val three = arrayOf("x" to listOf(1.0, 2.0, 3.0), "y" to listOf(1.0, 2.0, 3.0), "z" to listOf(1.0, 2.0, 3.0))
        val exit = Build.Exit(beat = 1, effect = "dissolve", by = DeliveryBy.Series)
        // A change before an exit on the same beat adds a series: the exit takes it away too.
        assertEquals(listOf("s2", "s1", "s0", "axes"), slotsOf(deck(finite, listOf(setSeries(*three), exit)), 1))
        // ...or removes one: the exit only has the series left.
        assertEquals(listOf("s0", "axes"), slotsOf(deck(finite, listOf(setSeries(three[0]), exit)), 1))
        // A change after an enter on the same beat is not part of the enter.
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series)
        assertEquals(listOf("axes", "s0", "s1"), slotsOf(deck(finite, listOf(enter, setSeries(*three))), 0))
        // A change that makes the chart a line before the build coarsens the unit it asks for.
        val coarsened = deck(finite, listOf(setSeries(*three, type = "line"), Build.Enter(beat = 2, effect = "dissolve", by = DeliveryBy.ElementInSet)), beats = 3)
        assertTrue("CHART_BY_COARSENED" in codes(coarsened), "${codes(coarsened)}")
        assertEquals(listOf("axes", "s0", "s1", "s2"), slotsOf(coarsened, 1, beat = 2))
    }

    @Test
    fun `an exit ends a perBeat delivery`() {
        val enter = Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Series, perBeat = true)
        val reEnter = Build.Enter(beat = 1, effect = "dissolve")
        fun stepsOn(d: DeckDocument, beat: Int, enterIndex: Int = 0) =
            SegmentPlanner.planSegment(d, "s", beat).tracks.any { it.nodeId == "c" && it.buildIndex == enterIndex }
        val chart = bars.copy(series = listOf(ChartSeries("x", listOf(1.0, 2.0, 3.0)), ChartSeries("y", listOf(4.0, 5.0, 6.0))))
        // Without an exit the second series arrives on beat 2.
        assertTrue(stepsOn(deck(chart, listOf(enter), beats = 4), 2))
        // An exit and a re-entry on beat 1 end the delivery: beat 2 has no step.
        assertTrue(!stepsOn(deck(chart, listOf(enter, Build.Exit(beat = 1, effect = "dissolve"), reEnter), beats = 4), 2))
        // An exit later on beat 2 does not cancel beat 2's step, which plays before it.
        assertTrue(stepsOn(deck(chart, listOf(enter, Build.Exit(beat = 2, effect = "dissolve")), beats = 4), 2))
        // ...but an exit listed before the enter on beat 2 plays first and ends it.
        assertTrue(!stepsOn(deck(chart, listOf(Build.Exit(beat = 2, effect = "dissolve"), enter), beats = 4), 2, enterIndex = 1))
    }
}
