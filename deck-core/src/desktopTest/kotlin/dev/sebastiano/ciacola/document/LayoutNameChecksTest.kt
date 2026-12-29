package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `UNKNOWN_LAYOUT_NAME`: names from CSS and other apps that the renderer draws as its default. */
class LayoutNameChecksTest {

    private fun issues(node: String): List<DocumentIssue> {
        val json = """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "names",
              "slides": [ { "id": "s0", "beats": [{}, {}], "nodes": [ $node ] } ]
            }
        """.trimIndent()
        val result = DeckDocumentCodec.decode(json)
        val success = assertIs<DeckDecodeResult.Success>(result, (result as? DeckDecodeResult.Failure)?.errors.toString())
        return success.lintIssues.filter { it.code == "UNKNOWN_LAYOUT_NAME" }
    }

    @Test
    fun `an unknown name is a warning that says what is drawn`() {
        val nodes = listOf(
            """{ "id": "n", "align": "top-left", "text": { "value": "A" } }""",
            """{ "id": "n", "text": { "value": "A", "align": "middle" } }""",
            """{ "id": "n", "row": { "children": [], "justify": "space-between" } }""",
            """{ "id": "n", "row": { "children": [], "alignItems": "middle" } }""",
            """{ "id": "n", "column": { "children": [], "alignItems": "flex-end" } }""",
            """{ "id": "n", "stack": { "children": [], "alignItems": "middle" } }""",
            """{ "id": "n", "image": { "src": "a.png", "fit": "crop" } }""",
        )
        for (node in nodes) {
            val issue = issues(node).singleOrNull()
            assertEquals("s0/n", issue?.address, node)
            assertEquals(IssueSeverity.LintWarning, issue?.severity, node)
            assertTrue("drawn as '" in issue?.message.orEmpty(), node)
        }
    }

    @Test
    fun `a change build that sets an unknown name is a warning too`() {
        val build = """{ "kind": "change", "beat": 1, "set": { "text": { "align": "centre" } } }"""
        assertEquals(1, issues("""{ "id": "n", "text": { "value": "A" }, "builds": [ $build ] }""").size)
    }

    @Test
    fun `every name that the renderer knows is fine, in any letter case`() {
        fun assertKnown(names: List<String>, node: (String) -> String) {
            for (name in names) assertEquals(emptyList(), issues(node(name)), name)
        }
        val corners = listOf("topStart", "TopLeft", "top", "topRight", "left", "start", "CENTER", "centerEnd", "right", "bottomLeft", "bottom", "bottomEnd")
        assertKnown(corners) { """{ "id": "n", "align": "$it", "text": { "value": "A" } }""" }
        assertKnown(corners) { """{ "id": "n", "stack": { "children": [], "alignItems": "$it" } }""" }
        assertKnown(listOf("start", "left", "Center", "right", "end", "justify")) { """{ "id": "n", "text": { "value": "A", "align": "$it" } }""" }
        assertKnown(listOf("start", "center", "end", "right", "spaceBetween", "spacearound", "spaceEvenly")) {
            """{ "id": "n", "row": { "children": [], "justify": "$it" } }"""
        }
        assertKnown(listOf("start", "center", "end", "bottom", "stretch")) { """{ "id": "n", "row": { "children": [], "alignItems": "$it" } }""" }
        assertKnown(listOf("contain", "Cover", "fill", "fitWidth", "fitHeight", "none")) { """{ "id": "n", "image": { "src": "a.png", "fit": "$it" } }""" }
    }
}
