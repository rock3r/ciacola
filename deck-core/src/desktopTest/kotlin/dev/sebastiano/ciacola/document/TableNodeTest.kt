package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `table` node (#166): JSON, canonical form and lint. */
class TableNodeTest {

    private val rows = listOf(listOf("Tool", "Cold", "Warm"), listOf("Gradle", "41 s", "6 s"), listOf("Bazel", "55 s", "4 s"))

    private fun deck(table: TablePayload, builds: List<Build> = emptyList(), h: Double = 450.0) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "tables",
        slides = listOf(
            SlideSpec(
                id = "s",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(100.0, 100.0, 900.0, h), table = table, builds = builds)),
            ),
        ),
    )

    private fun codes(d: DeckDocument) = DeckDocumentCodec.validate(d).map { it.code }

    private fun tableCodes(table: TablePayload, h: Double = 450.0) = codes(deck(table, h = h)).filter { it.startsWith("TABLE_") }

    @Test
    fun `tables round-trip canonically and a well-formed table lints clean`() {
        val table = TablePayload(
            rows = rows,
            headerColumns = 1,
            columnWidths = listOf(2.0, 1.0, 1.0),
            columnAlign = listOf(TableAlign.Start, TableAlign.End, TableAlign.End),
            banded = true,
            headerFill = "accent",
            lineColor = "#FF336699",
        )
        val d = deck(table)
        val printed = CanonicalJson.print(d)
        assertTrue("\"table\": {" in printed && "\"rows\": [" in printed && "\"end\"" in printed, printed)
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(printed)).document
        assertEquals(printed, CanonicalJson.print(decoded))
        assertEquals(table, decoded.slides.single().nodes.single().table)
        assertEquals(NodeKind.Table, d.slides.single().nodes.single().kind)
        assertTrue(codes(d).none { it.startsWith("TABLE_") || it.contains("UNKNOWN") }, "${codes(d)}")
    }

    @Test
    fun `defaults are one header row, no header column and no banding`() {
        val text = """
            {
              "format": 1, "id": "t", "title": "T",
              "slides": [{ "id": "s", "beats": [{}], "nodes": [{
                "id": "t", "frame": { "x": 0, "y": 0, "w": 800, "h": 400 },
                "table": { "rows": [["a", "b"], ["1", "2"]] }
              }] }]
            }
        """.trimIndent()
        val table = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(text)).document.slides.single().nodes.single().table!!
        assertEquals(1, table.headerRows)
        assertEquals(0, table.headerColumns)
        assertFalse(table.banded)
        assertEquals(2, table.columnCount)
    }

    @Test
    fun `lint names empty, ragged and misconfigured tables`() {
        assertEquals(listOf("TABLE_EMPTY"), tableCodes(TablePayload()))
        assertEquals(listOf("TABLE_EMPTY"), tableCodes(TablePayload(rows = listOf(emptyList(), emptyList()))))
        assertEquals(listOf("TABLE_RAGGED"), tableCodes(TablePayload(rows = listOf(listOf("a", "b"), listOf("1")))))
        assertEquals(listOf("TABLE_COLUMNS_LENGTH"), tableCodes(TablePayload(rows = rows, columnWidths = listOf(1.0, 2.0))))
        assertEquals(listOf("TABLE_COLUMNS_LENGTH"), tableCodes(TablePayload(rows = rows, columnAlign = List(4) { TableAlign.Center })))
        assertEquals(listOf("TABLE_BAD_WIDTH"), tableCodes(TablePayload(rows = rows, columnWidths = listOf(1.0, 0.0, Double.POSITIVE_INFINITY))).distinct())
        assertEquals(listOf("TABLE_HEADER_RANGE"), tableCodes(TablePayload(rows = rows, headerRows = 4)))
        assertEquals(listOf("TABLE_HEADER_RANGE"), tableCodes(TablePayload(rows = rows, headerColumns = -1)))
        assertEquals(listOf("TABLE_BAD_TEXT_SIZE"), tableCodes(TablePayload(rows = rows, textSize = 0.0)))
        assertEquals(listOf("TABLE_BAD_COLOR"), tableCodes(TablePayload(rows = rows, textColor = "not a colour!")))
        // 3 rows in 60 slide units is 20 per row, less than one 28-unit line of text.
        assertEquals(listOf("TABLE_ROWS_TOO_TIGHT"), tableCodes(TablePayload(rows = rows), h = 60.0))
    }

    @Test
    fun `a change that sets the table is allowed and its result is checked too`() {
        val change = Build.Change(
            beat = 1,
            set = buildJsonObject {
                put(
                    "table",
                    buildJsonObject {
                        put("rows", buildJsonArray { add(buildJsonArray { add(JsonPrimitive("a")); add(JsonPrimitive("b")) }); add(buildJsonArray { add(JsonPrimitive("1")) }) })
                    },
                )
            },
        )
        val d = deck(TablePayload(rows = rows), listOf(change))
        val changed = codes(d)
        assertTrue("TABLE_RAGGED" in changed, "$changed")
        assertTrue(changed.none { it.contains("UNKNOWN") || it.contains("SET_KEY") }, "$changed")
        assertEquals(changed.sorted(), IncrementalDeckValidator().validate(d).map { it.code }.sorted())
    }

    @Test
    fun `a change that makes only the frame lower is checked for rows that are too tight`() {
        fun codesWithHeight(h: Double): List<String> {
            val change = Build.Change(beat = 1, set = buildJsonObject { put("frame", buildJsonObject { put("h", h) }) })
            val d = deck(TablePayload(rows = rows), listOf(change))
            val found = codes(d)
            assertEquals(found.sorted(), IncrementalDeckValidator().validate(d).map { it.code }.sorted())
            return found.filter { it.startsWith("TABLE_") }
        }
        // 3 rows in 60 slide units is 20 per row, less than one 28-unit line of text.
        assertEquals(listOf("TABLE_ROWS_TOO_TIGHT"), codesWithHeight(60.0))
        assertEquals(emptyList(), codesWithHeight(300.0))
    }

    @Test
    fun `malformed table patches are load errors, not exceptions`() {
        val patches = listOf(
            """{ "rows": "nope" }""",
            """{ "rows": [[1, 2]] }""",
            """{ "headerRows": "two" }""",
            """{ "columnAlign": ["left"] }""",
            """{ "textSize": "big" }""",
        )
        for (patch in patches) {
            val text = """
                {
                  "format": 1, "id": "bad", "title": "Bad",
                  "slides": [{
                    "id": "s", "beats": [{}, {}],
                    "nodes": [{
                      "id": "t", "frame": { "x": 0, "y": 0, "w": 400, "h": 300 },
                      "table": { "rows": [["a"]] },
                      "builds": [{ "kind": "change", "beat": 1, "set": { "table": $patch } }]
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

    @Test
    fun `unknown table keys are reported like other payload keys`() {
        val text = """
            {
              "format": 1, "id": "t", "title": "T",
              "slides": [{ "id": "s", "beats": [{}], "nodes": [{
                "id": "t", "frame": { "x": 0, "y": 0, "w": 800, "h": 400 },
                "table": { "rows": [["a"]], "zebra": true }
              }] }]
            }
        """.trimIndent()
        val issues = when (val decoded = DeckDocumentCodec.decode(text)) {
            is DeckDecodeResult.Success -> decoded.lintIssues
            is DeckDecodeResult.Failure -> decoded.errors
            else -> error("unexpected $decoded")
        }
        assertTrue(issues.any { "zebra" in it.message || "zebra" in it.address }, "${issues.map { it.code to it.message }}")
    }
}
