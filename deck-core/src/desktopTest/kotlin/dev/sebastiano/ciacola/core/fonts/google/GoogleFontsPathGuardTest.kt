package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class GoogleFontsPathGuardTest {
    private val temp: Path = Files.createTempDirectory("google-fonts-guard")
    private val cacheDir: Path = temp.resolve("cache")
    private val deckDir: Path = temp.resolve("decks").also { Files.createDirectories(it) }
    private val transport = FakeTransport()

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    private fun embedder() = GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, TEST_REVISION), cacheDir))

    private fun store() = DeckDocumentStore(initialDocument = DeckDocument(id = "talk"), initialLoad = DeckLoadState.Loaded)

    private fun assertUnsafe(block: () -> Unit) {
        val error = assertFailsWith<GoogleFontsException> { block() }
        assertEquals(GoogleFontsException.Reason.UnsafePath, error.reason, error.message)
    }

    @Test
    fun `repository folders slugs and file names must be plain names`() {
        for (bad in listOf("ofl/../../etc", "ofl/bitter/../x", "/ofl/bitter", "other/bitter", "ofl/Bitter", "ofl/bit ter", "ofl/")) {
            assertUnsafe { GoogleFontsPathGuard.requireRepoDir(bad) }
        }
        GoogleFontsPathGuard.requireRepoDir("ofl/notosansnko_todelist")
        for (bad in listOf("..", ".", "a/b", "a\\b", "", ".hidden")) assertUnsafe { GoogleFontsPathGuard.requireSlug(bad) }
        for (bad in listOf("../x.ttf", "a/b.ttf", "a\\b.ttf", ".hidden.ttf", "x..ttf", "", "x\u0000.ttf")) {
            assertUnsafe { GoogleFontsPathGuard.requireFileName(bad) }
        }
        GoogleFontsPathGuard.requireFileName("Bitter-Italic[wght].ttf")
        GoogleFontsPathGuard.requireFileName("Roboto[wdth,wght].ttf")
        for (bad in listOf("main/../x", "HEAD", "abc", "../main")) assertUnsafe { GoogleFontsPathGuard.requireRevision(bad) }
        for (bad in listOf("../talk", "a/b", ".talk", "")) assertUnsafe { GoogleFontsPathGuard.requireDeckId(bad) }
    }

    @Test
    fun `resolveInside refuses parts that climb out`() {
        assertUnsafe { GoogleFontsPathGuard.resolveInside(temp, "..", "x") }
        assertUnsafe { GoogleFontsPathGuard.resolveInside(temp, "a/../../x") }
        assertEquals(temp.toAbsolutePath().normalize().resolve("a").resolve("b"), GoogleFontsPathGuard.resolveInside(temp, "a", "b"))
    }

    @Test
    fun `a catalog folder with traversal is refused before any request`() {
        val family = catalogFamily("Evil", "ofl/../../etc")

        assertUnsafe { embedder().embed(store(), GoogleFontsDeckLocation(deckDir, "talk"), listOf(family)) }

        assertEquals(emptyList(), transport.requests)
    }

    @Test
    fun `a METADATA file name with traversal is refused and nothing is written`() {
        val fake = variableFamily()
        val evil = fake.metadata.replace("filename: \"TestSerif[wght].ttf\"", "filename: \"../../escape.ttf\"")
        FakeFamily(fake.family, evil, fake.fonts, fake.licenseName, fake.license).serveFrom(transport, "jsdelivr")

        assertUnsafe { embedder().embed(store(), GoogleFontsDeckLocation(deckDir, "talk"), listOf(fake.family)) }

        assertTrue(transport.requests.none { "escape" in it })
        assertEquals(emptyList(), cacheDir.resolve("fonts").listDirectoryEntries())
        assertFalse(Files.exists(temp.resolve("escape.ttf")))
        assertFalse(Files.exists(cacheDir.resolve("escape.ttf")))
    }

    @Test
    fun `a symbolic link that leaves the deck folder is refused`() {
        val outside = temp.resolve("outside").also { Files.createDirectories(it) }
        Files.createSymbolicLink(deckDir.resolve("talk.assets"), outside)
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        assertUnsafe { embedder().embed(store, GoogleFontsDeckLocation(deckDir, "talk"), listOf(fake.family)) }

        assertEquals(emptyList(), outside.listDirectoryEntries())
        assertEquals(DeckDocument(id = "talk"), store.document)
    }

    @Test
    fun `a symbolic link that stays inside the deck folder is allowed`() {
        val real = deckDir.resolve("shared-assets").also { Files.createDirectories(it) }
        Files.createSymbolicLink(deckDir.resolve("talk.assets"), real)
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")

        embedder().embed(store(), GoogleFontsDeckLocation(deckDir, "talk"), listOf(fake.family))

        assertTrue(Files.isRegularFile(real.resolve("fonts/testserif/OFL.txt")))
    }

    @Test
    fun `a symbolic link in the cache that leaves it is refused`() {
        val outside = temp.resolve("outside-cache").also { Files.createDirectories(it) }
        Files.createDirectories(cacheDir.resolve("fonts"))
        Files.createSymbolicLink(cacheDir.resolve("fonts/testserif"), outside)
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")

        assertUnsafe { embedder().embed(store(), GoogleFontsDeckLocation(deckDir, "talk"), listOf(fake.family)) }

        assertEquals(emptyList(), outside.listDirectoryEntries())
    }

    @Test
    fun `file names are percent-encoded in download URLs`() {
        val source = GoogleFontsSource(transport, TEST_REVISION)
        assertEquals("Roboto%5Bwdth%2Cwght%5D.ttf", GoogleFontsSource.encodeSegment("Roboto[wdth,wght].ttf"))
        assertEquals(
            "https://cdn.jsdelivr.net/gh/google/fonts@$TEST_REVISION/ofl/bitter/Bitter%5Bwght%5D.ttf",
            source.jsDelivrUrl("ofl/bitter", "Bitter[wght].ttf"),
        )
        assertEquals(
            "https://raw.githubusercontent.com/google/fonts/$TEST_REVISION/ofl/bitter/Bitter-Italic%5Bwght%5D.ttf",
            source.rawUrl("ofl/bitter", "Bitter-Italic[wght].ttf"),
        )
    }

    @Test
    fun `METADATA faces skip comments and quoted braces`() {
        val faces = GoogleFontsMetadata.faces(variableFamily().metadata)
        assertEquals(
            listOf(
                GoogleFontMetadataFace("TestSerif-Italic[wght].ttf", "italic", 400),
                GoogleFontMetadataFace("TestSerif[wght].ttf", "normal", 400),
            ),
            faces,
        )
    }
}
