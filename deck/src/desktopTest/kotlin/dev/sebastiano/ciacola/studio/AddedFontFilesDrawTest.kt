package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontFiles
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import kotlin.test.Test
import kotlin.test.assertEquals

/** The font resolver uses new static files also when a variable font of the same family stays in the deck. */
class AddedFontFilesDrawTest {
    @Test
    fun `new files draw their weights and the variable font that stays draws the others`() {
        val variable = BundledFontCatalog.HankenGrotesk.first { !it.italic }.copy(family = "Mixed")
        val regular = BundledFontCatalog.Inter.first { it.weight == 400 && !it.italic }.copy(family = "Mixed")

        val declared = DeckFontFiles(mapOf("Mixed" to listOf(DeckFontFiles.LoadingFace(variable, setOf(400, 700)))))
            .withLoadingFaces("Mixed", listOf(regular), null)

        val faces = DeckFontResolver(declared).resolveFamily("Mixed")!!.faces.filter { !it.italic }.associate { it.weight to it.src }
        assertEquals(regular.src, faces[400])
        assertEquals(variable.src, faces[700])
    }

    @Test
    fun `a face stays for a weight that the new variable font does not have`() {
        val variable = BundledFontCatalog.Fredoka.copy(family = "Mixed")
        val black = BundledFontCatalog.Inter.first { it.weight == 900 && !it.italic }.copy(family = "Mixed")

        val declared = DeckFontFiles(mapOf("Mixed" to listOf(DeckFontFiles.LoadingFace(black, setOf(900)))))
            .withLoadingFaces("Mixed", listOf(variable), 300..700)

        val faces = DeckFontResolver(declared).resolveFamily("Mixed")!!.faces.filter { !it.italic }.associate { it.weight to it.src }
        assertEquals(variable.src, faces[700])
        assertEquals(black.src, faces[900])
    }
}
