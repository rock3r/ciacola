package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `chart` node: JSON, canonical form and lint. */
class ChartNodeTest {

    private val quarters = listOf("Q1", "Q2", "Q3", "Q4")

    private fun deck(chart: ChartPayload, builds: List<Build> = emptyList()) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "charts",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(NodeSpec(id = "sales", frame = FrameSpec(100.0, 100.0, 800.0, 450.0), chart = chart, builds = builds)),
            ),
        ),
    )

    private fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }

    @Test
    fun `charts round-trip canonically and a well-formed chart lints clean`() {
        val chart = ChartPayload(type = ChartType.Bar, categories = quarters, series = listOf(ChartSeries("2026", listOf(1.0, 3.0, 2.0, 4.0))))
        val d = deck(chart)
        val printed = CanonicalJson.print(d)
        assertTrue("\"chart\": {" in printed && "\"categories\": [" in printed, printed)
        assertEquals(printed, CanonicalJson.print(assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document))
        assertEquals(NodeKind.Chart, d.slides.single().nodes.single().kind)
        assertTrue(codes(d).none { it.startsWith("CHART_") || it.contains("UNKNOWN") }, "${codes(d)}")
    }

    @Test
    fun `lint names empty, mismatched and misused charts, including after a change`() {
        val series = listOf(ChartSeries("2026", listOf(1.0, 3.0)))
        assertTrue("CHART_EMPTY" in codes(deck(ChartPayload(categories = quarters))))
        assertTrue("CHART_SERIES_LENGTH" in codes(deck(ChartPayload(categories = quarters, series = series))))
        val pie = ChartPayload(type = ChartType.Pie, categories = listOf("a", "b"), series = listOf(ChartSeries("x", listOf(1.0, -2.0)), ChartSeries("y", listOf(1.0, 1.0))))
        val pieCodes = codes(deck(pie))
        assertTrue("CHART_PIE_SERIES" in pieCodes && "CHART_PIE_NEGATIVE" in pieCodes, "$pieCodes")
        val infinite = ChartPayload(categories = listOf("a", "b"), series = listOf(ChartSeries("x", listOf(1.0, Double.POSITIVE_INFINITY))))
        assertTrue("CHART_VALUE_NOT_FINITE" in codes(deck(infinite)))
        // A change that sets the chart is allowed and its result is checked too.
        val ok = ChartPayload(categories = quarters, series = listOf(ChartSeries("2026", listOf(1.0, 3.0, 2.0, 4.0))))
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put(
                    "chart",
                    buildJsonObject {
                        put("series", buildJsonArray { add(buildJsonObject { put("name", "2026"); put("values", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(5.0)) }) }) })
                    },
                )
            },
        )
        val changed = codes(deck(ok, listOf(change)))
        assertTrue("CHART_SERIES_LENGTH" in changed, "$changed")
        assertTrue(changed.none { it.contains("UNKNOWN") || it.contains("SET_KEY") }, "$changed")
        assertEquals(codes(deck(ok, listOf(change))).sorted(), IncrementalDeckValidator().validate(deck(ok, listOf(change))).map { it.code }.sorted())
    }

    @Test
    fun `a label size of zero or less is a warning where it is written`() {
        val ok = ChartPayload(categories = quarters, series = listOf(ChartSeries("2026", listOf(1.0, 3.0, 2.0, 4.0))))
        fun labelIssues(d: DeckDocument) = DeckDocumentCodec.validate(d).filter { it.code == "CHART_LABEL_SIZE" }
        fun change(labelSize: Double) = Build.Change(
            beat = 1,
            set = buildJsonObject { put("chart", buildJsonObject { put("labelSize", labelSize) }) },
        )
        for ((size, shown) in listOf(0.0 to "0", -5.0 to "-5")) {
            val authored = labelIssues(deck(ok.copy(labelSize = size))).single()
            assertEquals(IssueSeverity.LintWarning, authored.severity)
            assertTrue(authored.address.endsWith("/chart/labelSize"), authored.address)
            assertTrue("labelSize $shown " in authored.message && "24" in authored.message, authored.message)

            val changed = labelIssues(deck(ok, listOf(change(size)))).single()
            assertTrue(changed.address.endsWith("/builds[0]/set/chart/labelSize"), changed.address)
        }
        // A change that leaves the size alone does not repeat the warning, and a good size has none.
        val recolored = Build.Change(
            beat = 1,
            set = buildJsonObject { put("chart", buildJsonObject { put("type", "line") }) },
        )
        assertEquals(1, labelIssues(deck(ok.copy(labelSize = 0.0), listOf(recolored))).size)
        assertTrue(labelIssues(deck(ok.copy(labelSize = 0.5), listOf(change(48.0)))).isEmpty())
    }

    @Test
    fun `malformed chart patches are load errors, not exceptions`() {
        val patches = listOf(
            """{ "type": "invalid" }""",
            """{ "series": "nope" }""",
            """{ "series": [{ "name": "x", "values": ["a"] }] }""",
            """{ "categories": 3 }""",
            """{ "labelSize": "big" }""",
        )
        for (patch in patches) {
            val text = """
                {
                  "format": 1, "id": "bad", "title": "Bad",
                  "slides": [{
                    "id": "s", "beats": [{}, {}],
                    "nodes": [{
                      "id": "c", "frame": { "x": 0, "y": 0, "w": 400, "h": 300 },
                      "chart": { "categories": ["A"], "series": [{ "name": "x", "values": [1] }] },
                      "builds": [{ "kind": "change", "beat": 1, "set": { "chart": $patch } }]
                    }]
                  }]
                }
            """.trimIndent()
            val issues = when (val decoded = DeckDocumentCodec.decode(text)) {
                is DeckDecodeResult.Success -> decoded.lintIssues + DeckDocumentCodec.validate(decoded.document)
                is DeckDecodeResult.Failure -> decoded.errors
                else -> error("unexpected $decoded")
            }
            assertTrue(issues.any { it.code == "SET_INVALID_PATCH" && it.severity == IssueSeverity.LoadError }, "$patch: ${issues.map { it.code }}")
        }
    }
}
