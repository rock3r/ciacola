package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A side or a style that a change gives to a connector is checked like the one it starts with. */
class ConnectorChangeLintTest {

    private fun change(beat: Int, field: String, value: String) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("connector") { put(field, value) } })

    private fun lint(connector: ConnectorPayload, vararg builds: Build): List<DocumentLintIssue> {
        val link = NodeSpec(id = "link", connector = connector, builds = builds.toList())
        val out = linkedMapOf<String, DocumentLintIssue>()
        DocumentConnectorLint.collect(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(link)), 0, out)
        return out.values.toList()
    }

    @Test
    fun `an unknown side or style that a change sets is reported on its step`() {
        val issues = lint(ConnectorPayload(from = "a", to = "b"), change(1, "toAnchor", "diagonal"), change(2, "style", "zigzag"))
        assertEquals(listOf(1, 2), issues.map { it.beatIndex })
        assertTrue("the To side \"diagonal\"" in issues[0].detail, issues[0].detail)
        assertTrue("the style \"zigzag\"" in issues[1].detail, issues[1].detail)
    }

    @Test
    fun `each unknown name is reported once, on the first step that has it`() {
        // The change of the style keeps the unknown side of the connector.
        val issues = lint(
            ConnectorPayload(from = "a", to = "b", fromAnchor = "diagonal"),
            change(1, "style", "line"),
            change(2, "fromAnchor", "sideways"),
            change(3, "style", "arrow"),
        )
        assertEquals(
            listOf("connector:unknown_name:s:link:fromAnchor" to 0, "connector:unknown_name:s:link:fromAnchor:step2" to 2),
            issues.map { it.id to it.beatIndex },
        )
    }

    @Test
    fun `known names in a change are fine`() {
        assertEquals(
            emptyList(),
            lint(ConnectorPayload(from = "a", to = "b"), change(1, "toAnchor", "topCenter"), change(2, "style", "curvedArrow")),
        )
    }

    @Test
    fun `a change that does not decode is left to the build checks`() {
        val broken = Build.Change(beat = 1, set = buildJsonObject { put("connector", "a") })
        assertEquals(emptyList(), lint(ConnectorPayload(from = "a", to = "b"), broken))
    }
}
