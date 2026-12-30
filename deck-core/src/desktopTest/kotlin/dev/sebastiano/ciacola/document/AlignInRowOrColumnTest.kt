package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** `ALIGN_IN_ROW_OR_COLUMN`: a `row` and a `column` place their children, so an `align` of a child does nothing. */
class AlignInRowOrColumnTest {

    private fun issues(node: String, more: String = ""): List<DocumentIssue> {
        val result = DeckDocumentCodec.decode(
            """
                {
                  "format": $CURRENT_DECK_FORMAT_VERSION,
                  "id": "align",
                  "slides": [ { "id": "s0", "beats": [{}, {}], "nodes": [ $node ] } $more ]
                }
            """.trimIndent(),
        )
        val success = assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
        return success.lintIssues.filter { it.code == "ALIGN_IN_ROW_OR_COLUMN" || it.code == "UNKNOWN_LAYOUT_NAME" }
    }

    private fun child(fields: String) = """{ "id": "word", "text": { "value": "A" } $fields }"""

    private fun holder(kind: String, child: String) = """{ "id": "box", "$kind": { "children": [ $child ] } }"""

    @Test
    fun `the align of a child of a row or a column is a warning that names alignItems`() {
        for (kind in listOf("row", "column")) {
            val expected = DocumentIssue(
                IssueSeverity.LintWarning,
                "ALIGN_IN_ROW_OR_COLUMN",
                "s0/word",
                "The align 'center' does nothing, because 'box' is a $kind. Use alignItems of the $kind, which places all its children.",
            )
            assertEquals(listOf(expected), issues(holder(kind, child(""", "align": "center" """))))
        }
    }

    @Test
    fun `an align that places its element has no warning`() {
        val aligned = child(""", "align": "center" """)
        assertEquals(emptyList(), issues(aligned), "on the slide")
        assertEquals(emptyList(), issues(holder("stack", aligned)), "in a stack")
        assertEquals(emptyList(), issues(holder("row", """{ "id": "inner", "stack": { "children": [ $aligned ] } }""")), "in a stack in a row")
        assertEquals(
            emptyList(),
            issues("""{ "id": "box", "align": "center", "row": { "children": [ ${child("")} ], "alignItems": "center" } }"""),
            "the row itself",
        )
    }

    @Test
    fun `an unknown align in a row has only the warning that it does nothing`() {
        assertEquals(
            listOf("ALIGN_IN_ROW_OR_COLUMN"),
            issues(holder("row", child(""", "align": "middle" """))).map { it.code },
        )
    }

    @Test
    fun `a change build that sets an align in a row has the warning, and other changes do not repeat it`() {
        fun change(set: String) = """, "builds": [ { "kind": "change", "beat": 1, "set": $set } ] """
        assertEquals(
            listOf("ALIGN_IN_ROW_OR_COLUMN" to "s0/word#builds[0]/set"),
            issues(holder("row", child(change("""{ "align": "center" }""")))).map { it.code to it.address },
        )
        assertEquals(
            listOf("s0/word"),
            issues(holder("row", child(""", "align": "center" ${change("""{ "opacity": 0.5 }""")}"""))).map { it.address },
        )
    }

    @Test
    fun `an override that sets an align in a column has the warning`() {
        val again = """, { "id": "s1", "reprise": "s0", "overrides": { "word": { "align": "center" } } }"""
        assertEquals(
            listOf("ALIGN_IN_ROW_OR_COLUMN" to "s1/overrides/word"),
            issues(holder("column", child("")), more = again).map { it.code to it.address },
        )
    }
}
