package dev.sebastiano.ciacola.core.fonts

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckFontRemoval
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Deck-embedded font files (#34): a declared `src` loads from the folders the loader is given and
 * never from outside them, the Built-in group lists only bundled families the deck lacks, and a
 * family the deck still uses cannot be removed.
 */
class DeckEmbeddedFontFilesTest {
    private val root: File = Files.createTempDirectory("ciacola-embedded-fonts").toFile()

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun write(relative: String, bytes: ByteArray): File =
        File(root, relative).apply {
            parentFile.mkdirs()
            writeBytes(bytes)
        }

    @Test
    fun srcLoadsFromTheDeckAssetsFolder() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val file = write("talk.assets/fonts/bitter/Bitter[wght].ttf", bytes)
        val loader = ClasspathFontResourceLoader(fallbackDirectories = listOf(File(root, "talk.assets"), root))

        assertContentEquals(bytes, loader.load("fonts/bitter/Bitter[wght].ttf"))
        assertEquals(file.canonicalFile, loader.locateFile("fonts/bitter/Bitter[wght].ttf")?.canonicalFile)
    }

    @Test
    fun aDeckFileNamedLikeABuiltInFontLoadsFromTheDeck() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        write("talk.assets/fonts/mine/JetBrainsMono-Thin.ttf", bytes)
        val loader = ClasspathFontResourceLoader(fallbackDirectories = listOf(File(root, "talk.assets"), root))

        assertContentEquals(bytes, loader.load("fonts/mine/JetBrainsMono-Thin.ttf"))
    }

    @Test
    fun srcThatLeavesTheAssetsFolderIsRejected() {
        write("secret.ttf", byteArrayOf(9, 9))
        write("talk.assets/fonts/ok.ttf", byteArrayOf(1))
        val loader = ClasspathFontResourceLoader(fallbackDirectories = listOf(File(root, "talk.assets")))

        assertNull(loader.load("fonts/../../secret.ttf"))
        assertNull(loader.load("../secret.ttf"))
        assertNull(loader.load("..\\secret.ttf"))
        assertNull(loader.locateFile("fonts/../../secret.ttf"))
        // A path that stays inside the folder after `..` is still refused: `src` must be plain.
        assertNull(loader.load("fonts/x/../ok.ttf"))
    }

    @Test
    fun builtInFamiliesListBundledFacesTheDeckDoesNotDeclare() {
        val builtIn = DeckFontFamilyChoices.builtInFamilies(listOf("Inter", "jetbrainsmono"))
        assertFalse("Inter" in builtIn)
        assertFalse("JetBrains Mono" in builtIn, "the resolver's name matching applies")
        assertFalse("Noto Emoji" in builtIn, "the emoji fallback is not a text face")
        assertTrue("Fredoka" in builtIn)
        assertEquals(BundledFontCatalog.Inter, DeckFontFamilyChoices.builtInDeclarations("Inter"))
        assertEquals(emptyList(), DeckFontFamilyChoices.builtInDeclarations("Not Bundled"))
    }

    @Test
    fun aFamilyStillNamedByTheDeckIsInUse() {
        val fonts = listOf(BundledFontCatalog.Fredoka, BundledFontCatalog.Roboto)
        val doc = DeckDocument(
            id = "fonts",
            title = "Fonts",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to TextStyleOverride(font = "Fredoka")))),
            fonts = fonts,
            slides = listOf(SlideSpec(id = "s1")),
        )
        assertTrue(DeckFontRemoval.isInUse(doc, "Fredoka"))
        assertFalse(DeckFontRemoval.isInUse(doc, "Roboto"))
        assertEquals(listOf(BundledFontCatalog.Fredoka), DeckFontRemoval.withoutFamily(doc, "Roboto").fonts)
        // The only declared family is still checked.
        val only = doc.copy(fonts = listOf(BundledFontCatalog.Fredoka))
        assertTrue(DeckFontRemoval.isInUse(only, "Fredoka"))
    }
}
