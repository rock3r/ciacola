package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A font a deck embeds under `<deckId>.assets/fonts/` (#34) loads through the shared resolver that
 * Studio, the headless CLI, the linter and every export use, and a `src` cannot reach a file outside
 * the deck's folders.
 */
class DeckAssetsFontResolutionTest {
    private val deckDir: File = Files.createTempDirectory("ciacola-deck-assets-fonts").toFile()

    @AfterTest
    fun cleanUp() {
        deckDir.deleteRecursively()
    }

    /** A bundled OFL face copied into the temporary deck, under a family name nothing else declares. */
    private fun embed(relative: String): File {
        val source = File(assertNotNull(bundledFontsDirPath(), "bundled fonts folder"), "Fredoka-VariableFont_wdth_wght.ttf")
        return File(deckDir, relative).apply {
            parentFile.mkdirs()
            writeBytes(source.readBytes())
        }
    }

    private fun doc(id: String, src: String) = DeckDocument(
        id = id,
        title = "Embedded",
        fonts = listOf(DeckFontDeclaration(family = "Embedded Face", src = src, variable = true)),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun declaredSrcResolvesInsideTheDeckAssetsFolder() {
        val file = embed("talk.assets/fonts/embedded/Embedded[wdth,wght].ttf")
        val document = doc("talk", "fonts/embedded/Embedded[wdth,wght].ttf")

        val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
        val family = assertNotNull(resolver.resolveFamily("Embedded Face"), "embedded family loads: ${resolver.issues}")
        assertTrue(family.faces.isNotEmpty())
        assertTrue(resolver.variationAxes("Embedded Face").any { it.tag == "wght" }, "the embedded face keeps its fvar axes")
        assertEquals(file.canonicalFile, documentFontFile(document, deckDir.absolutePath, "fonts/embedded/Embedded[wdth,wght].ttf")?.canonicalFile)
    }

    @Test
    fun anotherDecksAssetsFolderIsNotSearched() {
        embed("other.assets/fonts/embedded/Embedded.ttf")
        val document = doc("talk", "fonts/embedded/Embedded.ttf")

        val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
        assertTrue(resolver.resolveFamily("Embedded Face")?.faces.isNullOrEmpty())
    }

    @Test
    fun srcThatLeavesTheDeckFoldersIsRejected() {
        val outside = Files.createTempDirectory("ciacola-outside-fonts").toFile()
        try {
            File(outside, "Outside.ttf").writeBytes(File(assertNotNull(bundledFontsDirPath()), "Fredoka-VariableFont_wdth_wght.ttf").readBytes())
            Files.createDirectories(File(deckDir, "fonts").toPath())
            // Both folders sit in the same temporary folder, so without the check this path would
            // reach the outside file from the deck folder.
            val escape = "fonts/../../${outside.name}/Outside.ttf"
            assertTrue(File(deckDir, escape).isFile, "the escape path points at a real file")
            val document = doc("talk", escape)

            val resolver = assertNotNull(createDocumentFontResolver(document, deckDir.absolutePath))
            assertTrue(resolver.resolveFamily("Embedded Face")?.faces.isNullOrEmpty(), "nothing loads from outside")
            assertTrue(resolver.issues.any { it.code == "FONT_RESOURCE_NOT_FOUND" })
            assertNull(documentFontFile(document, deckDir.absolutePath, escape))
        } finally {
            outside.deleteRecursively()
        }
    }

    /** Two decks in one folder with the same declarations each get the resolver for their own assets folder. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun rememberedResolverFollowsTheDeckId() = runComposeUiTest {
        embed("talk.assets/fonts/embedded/Embedded.ttf")
        var document by mutableStateOf(doc("talk", "fonts/embedded/Embedded.ttf"))
        var handle: Any? = null
        setContent { handle = rememberDocumentFontResolverHandle(document, deckDir.absolutePath) }
        waitForIdle()
        val talk = assertNotNull(handle as? DeckFontResolver)
        assertTrue(talk.resolveFamily("Embedded Face")?.faces.orEmpty().isNotEmpty(), "talk loads its own file")

        document = doc("other", "fonts/embedded/Embedded.ttf")
        waitForIdle()
        val other = assertNotNull(handle as? DeckFontResolver)
        assertNotSame(talk, other, "a new deck id gets a new resolver")
        assertTrue(other.resolveFamily("Embedded Face")?.faces.isNullOrEmpty(), "other has no file in its assets folder")
    }
}
