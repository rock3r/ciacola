package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Paddings, corner radii, text sizes and line heights that cannot be drawn: the deck loads, and the lint names them. */
class DrawnNumberChecksTest {

    private val codes = setOf("NEGATIVE_PADDING", "NEGATIVE_CORNER_RADIUS", "INVALID_TEXT_SIZE", "NEGATIVE_LINE_HEIGHT")

    /** The address and code of each issue that this test is about, in a deck that loads. */
    private fun issues(node: String, typography: String = "{}"): List<Pair<String, String>> {
        val json = """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "numbers",
              "themes": { "t": { "typography": $typography } },
              "defaultTheme": "t",
              "slides": [ { "id": "s0", "beats": [{}, {}, {}], "nodes": [ $node ] } ]
            }
        """.trimIndent()
        val result = DeckDocumentCodec.decode(json)
        val success = assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
        val found = success.lintIssues.filter { it.code in codes }
        assertEquals(emptyList(), found.filter { it.severity != IssueSeverity.LintError })
        return found.map { it.address to it.code }
    }

    @Test
    fun `a negative padding is a lint error on every kind of card`() {
        assertEquals(listOf("s0/box" to "NEGATIVE_PADDING"), issues("""{ "id": "box", "stack": { "children": [], "padding": -8 } }"""))
        assertEquals(
            listOf("s0/box" to "NEGATIVE_PADDING"),
            issues("""{ "id": "box", "row": { "children": [], "surface": { "fill": "surface", "padding": { "left": 8, "top": -4 } } } }"""),
        )
        assertEquals(listOf("s0/t" to "NEGATIVE_PADDING"), issues("""{ "id": "t", "text": { "value": "A", "surface": { "padding": -1 } } }"""))
        assertEquals(listOf("s0/c" to "NEGATIVE_PADDING"), issues("""{ "id": "c", "code": { "value": "a", "surface": { "padding": -1 } } }"""))
    }

    @Test
    fun `a negative corner radius, a size of zero and a negative line height are lint errors`() {
        assertEquals(
            listOf("s0/box" to "NEGATIVE_CORNER_RADIUS"),
            issues("""{ "id": "box", "column": { "children": [], "surface": { "cornerRadius": -12 } } }"""),
        )
        assertEquals(
            listOf("s0/t" to "INVALID_TEXT_SIZE", "s0/t" to "NEGATIVE_LINE_HEIGHT"),
            issues("""{ "id": "t", "text": { "value": "A", "size": 0, "lineHeight": -1 } }"""),
        )
        assertEquals(listOf("s0/t" to "INVALID_TEXT_SIZE"), issues("""{ "id": "t", "text": { "value": [ { "text": "A", "size": -20 } ] } }"""))
    }

    @Test
    fun `a theme role gets the same checks`() {
        val typography = """{ "body": { "size": -40 }, "code": { "lineHeight": -20 } }"""
        assertEquals(
            listOf("<root>/themes/t/body" to "INVALID_TEXT_SIZE", "<root>/themes/t/code" to "NEGATIVE_LINE_HEIGHT"),
            issues("""{ "id": "t", "text": { "value": "A" } }""", typography),
        )
    }

    @Test
    fun `a change build is reported for what it changes, not for what the element had`() {
        val changes = """
            "builds": [
              { "kind": "change", "beat": 1, "set": { "stack": { "padding": -8 } } },
              { "kind": "change", "beat": 2, "set": { "opacity": 0.5 } }
            ]
        """.trimIndent()
        assertEquals(
            listOf("s0/box#builds[0]/set" to "NEGATIVE_PADDING"),
            issues("""{ "id": "box", "stack": { "children": [], "padding": 8 }, $changes }"""),
        )
        assertEquals(
            listOf("NEGATIVE_PADDING"),
            issues("""{ "id": "box", "stack": { "children": [], "padding": -8 }, $changes }""").map { it.second },
        )
    }

    @Test
    fun `values that can be drawn have no issue`() {
        val box = """
            { "id": "box", "stack": { "padding": 0, "surface": { "cornerRadius": 0, "padding": 24 }, "children": [
              { "id": "t", "text": { "value": "A", "size": 40, "lineHeight": 1.2 } } ] } }
        """.trimIndent()
        assertEquals(emptyList(), issues(box))
    }
}
