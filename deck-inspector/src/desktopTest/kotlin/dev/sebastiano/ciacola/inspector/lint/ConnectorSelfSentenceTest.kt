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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The deck check names a connector that joins an element to itself, that element and the Build Step. */
class ConnectorSelfSentenceTest {

    private fun box(id: String, name: String) = NodeSpec(
        id = id,
        name = name,
        frame = FrameSpec(w = 100.0, h = 50.0),
        shape = ShapePayload(geometry = ShapeGeometry.Rect),
    )

    @Test
    fun `the sentence has the names and the build step that Studio shows`() {
        val toItself = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("connector") { put("to", "n1") } })
        val arrow = NodeSpec(id = "n3", name = "Arrow", connector = ConnectorPayload(from = "n1", to = "n2"), builds = listOf(toItself))
        val deck = DeckDocument(
            id = "d",
            slides = listOf(
                SlideSpec(id = "s", beats = List(2) { BeatSpec() }, nodes = listOf(box("n1", "Price card"), box("n2", "Total"), arrow)),
            ),
        )
        val issue = runBlocking { DocumentDeckLintEngine().use { it.lintSingleSlide(deck, 0, includeStructuralInsights = false) } }
            .issues.single { it.code == "CONNECTOR_JOINS_ITSELF" }
        assertEquals(1, issue.beatIndex)
        assertEquals(
            "\u201CArrow\u201D joins \u201CPrice card\u201D to itself on Build Step 2, so its line crosses that element.",
            plainLintSentence(issue, deck),
        )
    }
}
