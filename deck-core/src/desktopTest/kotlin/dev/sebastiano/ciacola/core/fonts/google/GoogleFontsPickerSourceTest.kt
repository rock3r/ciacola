package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogSource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Google Fonts source of the Studio font pickers: the catalog search they list, the cheap
 * "downloaded" check, and the embed that a picker commits together with its own change in one
 * undo step. Every download goes through [FakeTransport]; no test reaches the network.
 */
@OptIn(ExperimentalPathApi::class)
class GoogleFontsPickerSourceTest {
    private val temp: Path = Files.createTempDirectory("google-fonts-picker")
    private val cacheDir: Path = temp.resolve("cache")
    private val deckDir: Path = temp.resolve("decks").also { Files.createDirectories(it) }
    private val transport = FakeTransport()

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    private fun deck() = DeckDocument(
        id = "talk",
        fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf", weight = 400)),
    )

    private fun cache() = GoogleFontsCache(GoogleFontsSource(transport, TEST_REVISION), cacheDir)

    @Test
    fun `commit applies the caller's change in the same undo step as the fonts`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = DeckDocumentStore(initialDocument = deck(), initialLoad = DeckLoadState.Loaded)
        val before = store.document

        val prepared = GoogleFontEmbedder(cache()).prepare(GoogleFontsDeckLocation(deckDir, "talk"), listOf(fake.family))
        val result = prepared.commit(store, label = "Add font family “Test Serif”", then = { it.copy(title = "Uses ${it.fonts.last().family}") })

        assertTrue(result.committed)
        assertEquals("Uses Test Serif", store.document.title)
        assertEquals(listOf("Add font family “Test Serif”"), store.undoHistoryLabels())
        store.undo()
        assertEquals(before, store.document, "one undo removes both the fonts and the caller's change")
    }

    @Test
    fun `a change that the deck refuses removes the copied files`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = DeckDocumentStore(initialDocument = deck(), initialLoad = DeckLoadState.Loaded)
        val location = GoogleFontsDeckLocation(deckDir, "talk")

        val prepared = GoogleFontEmbedder(cache()).prepare(location, listOf(fake.family))
        assertFailsWith<GoogleFontsException> {
            prepared.commit(store, label = "Add", then = { throw IllegalArgumentException("no such build") })
        }

        assertFalse(Files.exists(location.assetsDir.resolve("fonts/testserif")))
        assertEquals(deck(), store.document)
    }

    @Test
    fun `hasCopy reads the cache record and never the network`() {
        val fake = variableFamily()
        val cache = cache()
        assertFalse(cache.hasCopy(fake.family), "an empty cache has no copy")

        fake.serveFrom(transport, "jsdelivr")
        cache.fetch(fake.family)
        transport.requests.clear()

        assertTrue(cache.hasCopy(fake.family))
        assertFalse(cache.hasCopy(catalogFamily("Other Sans", "ofl/othersans")))
        assertEquals(emptyList(), transport.requests)
    }

    @Test
    fun `the picker source embeds through the embedder and its commit is one undo step`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val catalog = GoogleFontsCatalog(GoogleFontsCatalogSource(repository = "google/fonts", revision = TEST_REVISION), listOf(fake.family))
        val source = DeckGoogleFontsPickerSource(location = { GoogleFontsDeckLocation(deckDir, "talk") }, catalog = { catalog }, transport = transport, cacheDir = cacheDir)
        val store = DeckDocumentStore(initialDocument = deck(), initialLoad = DeckLoadState.Loaded)

        val prepared = source.prepare(fake.family) {}
        assertEquals("Test Serif", prepared.family)
        assertTrue(prepared.commit(store, "Add font family “Test Serif”") { it })

        assertTrue(store.document.fonts.any { it.family == "Test Serif" && it.src == "fonts/testserif/TestSerif[wght].ttf" })
        assertEquals(listOf("Add font family “Test Serif”"), store.undoHistoryLabels())
    }

    @Test
    fun `the faces for a preview are the files of the cache and not a broken one of the deck`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val catalog = GoogleFontsCatalog(GoogleFontsCatalogSource(repository = "google/fonts", revision = TEST_REVISION), listOf(fake.family))
        val source = DeckGoogleFontsPickerSource(location = { GoogleFontsDeckLocation(deckDir, "talk") }, catalog = { catalog }, transport = transport, cacheDir = cacheDir)
        val faces = source.previewFaces(fake.family) {}
        assertTrue(faces.isNotEmpty())

        // The deck has a broken copy of each file.
        val assets = deckDir.resolve("talk.assets")
        val inCache = ClasspathFontResourceLoader(fallbackDirectories = listOf(source.previewFontsDir.toFile()))
        for (src in faces.map { assertNotNull(it.src) }) {
            val name = src.substringAfterLast('/')
            val broken = assets.resolve("fonts/testserif/$name")
            Files.createDirectories(broken.parent)
            Files.write(broken, "broken".toByteArray())

            assertContentEquals(Files.readAllBytes(cacheDir.resolve("fonts/testserif/$name")), inCache.load(src))
            assertFalse(Files.exists(assets.resolve(src)), "a file of the deck has this path: $src")
        }
    }

    @Test
    fun `a deck that is not a file cannot take Google Fonts`() {
        val fake = variableFamily()
        val catalog = GoogleFontsCatalog(GoogleFontsCatalogSource(repository = "google/fonts", revision = TEST_REVISION), listOf(fake.family))
        val source = DeckGoogleFontsPickerSource(location = { null }, catalog = { catalog }, transport = transport, cacheDir = cacheDir)

        val error = assertFailsWith<GoogleFontsException> { source.prepare(fake.family) {} }
        assertEquals(GoogleFontsException.Reason.Rejected, error.reason)
        assertEquals(emptyList(), transport.requests)
    }

    @Test
    fun `warming up the downloads prepares the font cache transport once and sends no request`() {
        val source = DeckGoogleFontsPickerSource(location = { null }, transport = transport, cacheDir = cacheDir)

        repeat(3) { source.warmUpDownloads() }

        assertEquals(1, transport.warmUps.get(), "Only the first warm-up reaches the transport.")
        assertEquals(emptyList(), transport.requests)
    }

    @Test
    fun `a failed download warm-up is quiet`() {
        val failing = object : GoogleFontsTransport by transport {
            override fun warmUp() = throw IllegalStateException("No TLS provider")
        }
        val source = DeckGoogleFontsPickerSource(location = { null }, transport = failing, cacheDir = cacheDir)

        source.warmUpDownloads()
        source.warmUpDownloads()
    }

    @Test
    fun `the search leaves out families the deck declares and the bundled ones`() {
        val catalog = GoogleFontsCatalog(
            source = null,
            families = listOf(
                catalogFamily("Bitter", "ofl/bitter"),
                catalogFamily("Inter", "ofl/inter"),
                catalogFamily("Montserrat", "ofl/montserrat"),
                catalogFamily("Lobster", "ofl/lobster"),
            ),
        )

        val all = DeckGoogleFontsPickerSource.searchCatalog(catalog, "", declaredFamilies = listOf("lobster"), limit = 10).map { it.family }
        // Inter and Montserrat ship with Ciacola, and the deck declares Lobster.
        assertEquals(listOf("Bitter"), all)
        assertEquals(emptyList(), DeckGoogleFontsPickerSource.searchCatalog(catalog, "bitter", emptyList(), limit = 0))
    }
}
