package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.LoupeGlass
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The glass loupe demo deck validates and exercises emerge, lift, a zoom override, melt and nearest sampling. */
class GlassLoupeDeckTest {

    private val file = listOf(
        File("docs/decks/glass-loupe.deck.json"),
        File("../docs/decks/glass-loupe.deck.json"),
    ).first { it.isFile }

    @Test
    fun `glass loupe deck validates cleanly`() {
        val decoded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText()))
        val problems = DeckDocumentCodec.validate(
            decoded.document,
            specimens = AllDocumentDecks.allSpecimens,
            assetExists = { File(file.parentFile, "glass-loupe.assets/$it").isFile },
        )
        assertEquals(emptyList(), problems.filter { it.severity == IssueSeverity.LoadError || it.severity == IssueSeverity.LintError })
        assertTrue(problems.none { it.code.startsWith("LOUPE_") }, "$problems")
    }

    @Test
    fun `glass loupe deck covers every glass build`() {
        val doc = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(file.readText())).document
        val loupes = doc.slides.flatMap { it.nodes }.filter { it.loupe?.isGlass == true }
        val effects = loupes.flatMap { it.builds }.mapNotNull {
            when (it) {
                is Build.Enter -> it.effect
                is Build.Exit -> it.effect
                else -> null
            }
        }.toSet()
        assertEquals(LoupeGlass.GLASS_EFFECTS, effects)
        val changes = loupes.flatMap { it.builds }.filterIsInstance<Build.Change>().mapNotNull { it.set["loupe"] }.map { it.toString() }
        assertTrue(changes.count { "lift" in it } >= 2, "lifts in two beats: $changes")
        assertTrue(changes.any { "zoom" in it }, "one beat overrides zoom: $changes")
        assertTrue(loupes.any { it.loupe?.bitmapSampling == "nearest" })
    }
}
