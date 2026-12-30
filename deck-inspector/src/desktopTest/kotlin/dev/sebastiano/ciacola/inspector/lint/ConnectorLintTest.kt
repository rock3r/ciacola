package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ConnectorPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ContainerPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A connector side or style that Studio does not know is reported, not drawn silently as its default (#321). */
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

    @Test
    fun anUnknownNameReadsAsAFullSentenceWithTheChoicesOfTheInspector() {
        val link = NodeSpec(
            id = "link",
            name = "Arrow to total",
            connector = ConnectorPayload(from = "a", to = "b", fromAnchor = "diagonal", style = "zigzag"),
        )
        val deck = DeckDocument(id = "d", slides = listOf(SlideSpec(id = "s", nodes = listOf(link))))
        val out = linkedMapOf<String, DocumentLintIssue>()
        DocumentConnectorLint.collect(deck.slides.single(), 0, out)
        assertEquals(
            listOf(
                "Connector \u201CArrow to total\u201D has the From side \"diagonal\", which Studio does not know, so Studio draws it " +
                    "as Auto. Choose Auto, Top, Bottom, Left, Right or Center.",
                "Connector \u201CArrow to total\u201D has the style \"zigzag\", which Studio does not know, so Studio draws it " +
                    "as Arrow. Choose Arrow, Line, Curved arrow, Orthogonal or Tree edge.",
            ),
            out.values.map { plainLintSentence(it, deck) },
        )
    }

    @Test
    fun anEndWhoseElementLeftIsNamedAsStudioNamesItWithItsBuildStep() = runBlocking {
        fun box(id: String, name: String, exitOn: Int) = NodeSpec(
            id = id,
            name = name,
            frame = FrameSpec(w = 100.0, h = 50.0),
            shape = ShapePayload(geometry = ShapeGeometry.Rect),
            builds = listOf(Build.Exit(beat = exitOn, effect = "dissolve")),
        )
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(
                        box("n1", "Price card", exitOn = 2),
                        box("n2", "Total", exitOn = 0),
                        NodeSpec(id = "n3", name = "Arrow", connector = ConnectorPayload(from = "n1", to = "n2")),
                    ),
                ),
            ),
        )
        val issues = DocumentDeckLintEngine().use { it.lintSingleSlide(deck, 0, includeStructuralInsights = false) }.issues
            .filter { it.code == "CONNECTOR_END_LEFT" }
        assertEquals(
            listOf(
                "\u201CArrow\u201D ends at \u201CTotal\u201D, which is no longer on the slide on Build Step 1.",
                "\u201CArrow\u201D starts at \u201CPrice card\u201D, which is no longer on the slide on Build Step 3.",
            ),
            issues.map { plainLintSentence(it, deck) },
        )
        assertEquals(listOf(0, 2), issues.map { it.beatIndex })
    }
}
