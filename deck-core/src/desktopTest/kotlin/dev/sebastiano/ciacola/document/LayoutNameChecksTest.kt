package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** `UNKNOWN_LAYOUT_NAME`: names from CSS and other apps that the renderer draws as its default. */
class LayoutNameChecksTest {

    private fun issues(node: String): List<DocumentIssue> = slideIssues(""" "nodes": [ $node ] """)

    private fun slideIssues(fields: String, more: String = ""): List<DocumentIssue> {
        val json = """
            {
              "format": $CURRENT_DECK_FORMAT_VERSION,
              "id": "names",
              "slides": [ { "id": "s0", "beats": [{}, {}], $fields } $more ]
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

    @Test
    fun `an unknown fit of code is a warning that says what is drawn, and its letter case counts`() {
        for (fit in listOf("contain", "FillWidth", "shrinktowidth")) {
            val issue = issues("""{ "id": "n", "code": { "value": "a", "fit": "$fit" } }""").singleOrNull()
            assertEquals("s0/n", issue?.address, fit)
            assertEquals(IssueSeverity.LintWarning, issue?.severity, fit)
            assertEquals(
                "Unknown code fit '$fit', drawn as code without a fit, so the card is as wide as the code. " +
                    "Use one of fillWidth, compact, shrinkToWidth, in the same letter case.",
                issue?.message,
            )
        }
        for (fit in listOf("fillWidth", "compact", "shrinkToWidth", "default")) {
            assertEquals(emptyList(), issues("""{ "id": "n", "code": { "value": "a", "fit": "$fit" } }"""), fit)
        }
        assertEquals(emptyList(), issues("""{ "id": "n", "code": { "value": "a" } }"""))
    }

    @Test
    fun `an unknown fit of an image fill names what is drawn and the default of its place`() {
        fun fill(fit: String) = """{ "image": { "src": "a.png", "fit": "$fit" } }"""
        fun surface(fit: String) = """ "surface": { "fill": ${fill(fit)} } """
        val target = """{ "id": "t", "text": { "value": "A" } }"""
        val places = mapOf<String, (String) -> String>(
            "cover text" to { fit -> """{ "id": "n", "text": { "value": "A", ${surface(fit)} } }""" },
            "cover code" to { fit -> """{ "id": "n", "code": { "value": "a", ${surface(fit)} } }""" },
            "cover stack" to { fit -> """{ "id": "n", "stack": { "children": [], ${surface(fit)} } }""" },
            "cover row" to { fit -> """{ "id": "n", "row": { "children": [], ${surface(fit)} } }""" },
            "cover column" to { fit -> """{ "id": "n", "column": { "children": [], ${surface(fit)} } }""" },
            "fill shape" to { fit -> """{ "id": "n", "shape": { "geometry": "rect", "fill": ${fill(fit)} } }""" },
        )
        for ((place, node) in places) {
            val issue = issues(node("stretch")).singleOrNull()
            assertEquals("s0/n", issue?.address, place)
            assertTrue("image fit 'stretch', drawn as 'contain'." in issue?.message.orEmpty(), "$place: $issue")
            assertTrue(issue?.message.orEmpty().endsWith("Without a fit, it is '${place.substringBefore(' ')}'."), "$place: $issue")
            assertEquals(emptyList(), issues(node("FitWidth")), place)
        }

        fun lens(fit: String) = """{ "id": "n", "loupe": { "target": "t", "children": [ $target ], "lensFill": ${fill(fit)} } }"""
        val lensIssue = issues(lens("stretch")).singleOrNull()
        assertTrue("a lens draws only a solid color" in lensIssue?.message.orEmpty(), "$lensIssue")
        assertEquals(emptyList(), issues(lens("cover")))

        val background = slideIssues(""" "background": ${fill("stretch")} """).singleOrNull()
        assertEquals("s0", background?.address)
        assertEquals(
            "Unknown background image fit 'stretch', drawn as 'contain'. " +
                "Use one of contain, cover, fill, fitWidth, fitHeight, none. Without a fit, it is 'cover'.",
            background?.message,
        )
        assertEquals(emptyList(), slideIssues(""" "background": ${fill("cover")} """))
    }

    @Test
    fun `a change build or an override that sets an unknown fit is a warning at its own address`() {
        fun change(set: String) = """ "builds": [ { "kind": "change", "beat": 1, "set": $set } ] """
        val code = issues("""{ "id": "n", "code": { "value": "a" }, ${change("""{ "code": { "fit": "contain" } }""")} }""")
        assertEquals(listOf("s0/n#builds[0]/set"), code.map { it.address })

        val badFill = """{ "image": { "src": "a.png", "fit": "stretch" } }"""
        val shape = issues("""{ "id": "n", "shape": { "geometry": "rect" }, ${change("""{ "shape": { "fill": $badFill } }""")} }""")
        assertEquals(listOf("s0/n#builds[0]/set"), shape.map { it.address })

        val stored = issues("""{ "id": "n", "shape": { "geometry": "rect", "fill": $badFill }, ${change("""{ "opacity": 0.5 }""")} }""")
        assertEquals(listOf("s0/n"), stored.map { it.address }, "the change does not repeat it")

        val override = slideIssues(
            """ "nodes": [ { "id": "n", "code": { "value": "a" } } ] """,
            more = """, { "id": "s1", "reprise": "s0", "overrides": { "n": { "code": { "fit": "contain" } } } }""",
        )
        assertEquals(listOf("s1/overrides/n"), override.map { it.address })
    }
}
