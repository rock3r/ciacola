package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.SimAction
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The particles demo deck validates and exercises bursts, emitter switches and freezing. */
class ParticlesDeckTest {

    private val file = listOf(
        File("docs/decks/particles.deck.json"),
        File("../docs/decks/particles.deck.json"),
    ).first { it.isFile }

    @Test
    fun `particles deck validates cleanly`() {
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(decoded.document, specimens = AllDocumentDecks.allSpecimens)
        assertEquals(emptyList(), problems.filter { it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError })
        assertTrue(problems.none { it.code.startsWith("PARTICLES_") || it.code.startsWith("SIM_") }, "$problems")
    }

    @Test
    fun `particles deck covers every sim action`() {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText())).document
        val actions = doc.slides.flatMap { it.nodes }.flatMap { it.builds }.filterIsInstance<Build.Sim>().map { it.action }.toSet()
        assertEquals(SimAction.entries.toSet(), actions)
    }
}
