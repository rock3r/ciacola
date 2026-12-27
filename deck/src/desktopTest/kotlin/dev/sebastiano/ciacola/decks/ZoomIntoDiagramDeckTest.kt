package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.render.auditDocumentMotion
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintEngine
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The example for "zoom into a part of a slide" has no problems, and does what the recipe says. */
class ZoomIntoDiagramDeckTest {

    private val file = listOf(
        File("docs/decks/zoom-into-diagram.deck.json"),
        File("../docs/decks/zoom-into-diagram.deck.json"),
    ).first { it.isFile }

    private fun document(): DeckDocument = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText())).document

    @Test
    fun `the deck validates cleanly`() {
        val problems = DeckDocumentCodec.validate(document())
        assertEquals(emptyList(), problems.filter { it.severity != IssueSeverity.LintWarning })
    }

    @Test
    fun `the deck check finds no error and nothing at the edge of the slide`() {
        val issues = runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(document()).issues } }
        assertEquals(emptyList(), issues.filter { it.severity == LintSeverity.Error || it.code == "SAFE_AREA_BLEED" })
    }

    @Test
    fun `the motion audit finds nothing`() = assertEquals(emptyList(), auditDocumentMotion(document()))

    @Test
    fun `the diagram zooms, moves and goes back, and a child enters while it is enlarged`() {
        val diagram = document().slides.single().nodes.first { it.id == "shop:diagram" }
        val scales = (0..4).map { JsonMergePatch.resolveNodeAtBeat(diagram, it).scale?.scaleX ?: 1.0 }
        assertEquals(listOf(1.0, 2.0, 2.0, 2.0, 1.0), scales)

        // The offsets are those of the formulas, for the two regions that the notes name.
        fun offsetFor(x: Double, y: Double) = 960.0 - 2.0 * (x + 480.0) to 540.0 - 2.0 * (y + 270.0)
        fun offsetAt(step: Int) = JsonMergePatch.resolveNodeAtBeat(diagram, step).offset?.let { it.x to it.y }
        assertEquals(offsetFor(960.0, 180.0), offsetAt(1))
        assertEquals(offsetFor(30.0, 450.0), offsetAt(3))

        assertTrue(diagram.children.any { child -> child.builds.any { it is Build.Enter && it.beat == 2 } })
    }
}
