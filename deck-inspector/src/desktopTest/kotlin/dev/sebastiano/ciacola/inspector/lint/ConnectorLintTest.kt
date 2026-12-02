package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A connector side or style the renderer does not know is reported, not drawn silently as its default (#321). */
class ConnectorLintTest {

    private fun lint(vararg connectors: ConnectorPayload): List<DocumentLintIssue> {
        val slide = SlideSpec(
            id = "s",
            nodes = listOf(
                NodeSpec(id = "a", frame = FrameSpec(w = 100.0, h = 50.0), stack = ContainerPayload()),
                NodeSpec(id = "b", frame = FrameSpec(x = 300.0, w = 100.0, h = 50.0), stack = ContainerPayload()),
            ) + connectors.mapIndexed { i, c -> NodeSpec(id = "link$i", connector = c) },
        )
        val out = linkedMapOf<String, DocumentLintIssue>()
        DocumentConnectorLint.collect(slide, 0, out)
        return out.values.toList()
    }

    @Test
    fun knownNamesAndDeckSchemaAliasesAreFine() {
        assertEquals(
            emptyList(),
            lint(
                ConnectorPayload(from = "a", to = "b"),
                ConnectorPayload(from = "a", to = "b", fromAnchor = "topCenter", toAnchor = "bottom", style = "elbow"),
                ConnectorPayload(from = "a", to = "b", style = "curvedArrow"),
            ),
        )
    }

    @Test
    fun anUnknownSideOrStyleIsAWarningThatNamesWhatItReadsAs() {
        val issues = lint(ConnectorPayload(from = "a", to = "b", fromAnchor = "diagonal", style = "zigzag"))
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.code == DocumentConnectorLint.CODE && it.severity == LintSeverity.Warning && it.nodeId == "link0" })
        assertTrue(issues.any { "diagonal" in it.detail && "Auto" in it.detail }, issues.joinToString { it.detail })
        assertTrue(issues.any { "zigzag" in it.detail && "Arrow" in it.detail }, issues.joinToString { it.detail })
    }
}
