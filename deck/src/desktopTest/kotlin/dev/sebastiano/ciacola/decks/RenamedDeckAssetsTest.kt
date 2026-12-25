package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.documentFontFile
import dev.sebastiano.ciacola.forExternalFile
import dev.sebastiano.ciacola.studio.resolveDeckAssetsRootDir
import dev.sebastiano.ciacola.studio.resolveDeckFontsDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A deck file that was renamed keeps its id. Its images and fonts load from the same folder. */
class RenamedDeckAssetsTest {
    private val dir: Path = Files.createTempDirectory("ciacola-renamed-deck").toAbsolutePath().normalize()
    private val src = "fonts/acme/Acme.ttf"
    private val document = DeckDocument(
        id = "talk",
        title = "Talk",
        fonts = listOf(DeckFontDeclaration(family = "Acme", src = src)),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun write(relative: String): Path = dir.resolve(relative).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, relative)
    }

    private fun renamedDeck(): DeckSource.File {
        val file = dir.resolve("talk-2026.deck.json")
        Files.writeString(file, CanonicalJson.print(document))
        val entry = DeckEntry.forExternalFile(file)
        assertEquals("talk", entry.id)
        return assertIs<DeckSource.File>(resolveDeckSource(entry, decksDirProperty = null))
    }

    private fun fontOf(source: DeckSource): Path? = documentFontFile(document, resolveDeckFontsDir(source), src)?.toPath()

    @Test
    fun imagesAndFontsUseTheFolderNamedAfterTheFile() {
        val image = write("talk-2026.assets/hero.png")
        val font = write("talk-2026.assets/$src")
        val source = renamedDeck()

        val root = Path.of(checkNotNull(resolveDeckAssetsRootDir(source, fallbackResourceDir = null)))
        assertTrue(Files.isSameFile(image, root.resolve("hero.png")))
        assertEquals(font, fontOf(source))
        assertEquals(root, source.googleFontsLocation("talk").assetsDir, "a Google font goes to the same folder")
    }

    @Test
    fun fontsInTheFolderNamedAfterTheIdStillLoad() {
        val font = write("talk.assets/$src")
        val source = renamedDeck()
        assertEquals(font, fontOf(source))
        assertEquals(dir.resolve("talk.assets"), source.googleFontsLocation("talk").assetsDir)

        // The renamed folder has only images: a font that an older version put in the other one still loads.
        write("talk-2026.assets/hero.png")
        assertEquals(font, fontOf(renamedDeck()))
    }

    @Test
    fun anotherDecksFolderIsNotSearched() {
        write("other.assets/$src")
        assertNull(fontOf(renamedDeck()))
        write("talk-2026.assets/hero.png")
        assertNull(fontOf(renamedDeck()))
    }
}
