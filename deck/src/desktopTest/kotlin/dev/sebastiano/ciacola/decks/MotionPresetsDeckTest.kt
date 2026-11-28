package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import java.io.File
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The example motion presets deck validates against the combined specimen registry. */
class MotionPresetsDeckTest {

    @Test
    fun `motion presets deck resolves every specimen ref`() {
        val file = listOf(
            File("docs/decks/motion-presets.deck.json"),
            File("../docs/decks/motion-presets.deck.json"),
        ).first { it.isFile }
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(decoded.document, specimens = AllDocumentDecks.allSpecimens).filter {
            it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError
        }
        assertTrue(problems.isEmpty(), "$problems")
    }
}
