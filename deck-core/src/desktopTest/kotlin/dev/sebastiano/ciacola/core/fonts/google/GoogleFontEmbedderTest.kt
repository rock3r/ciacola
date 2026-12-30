package dev.sebastiano.ciacola.core.fonts.google

import androidx.compose.ui.text.font.FontWeight
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontResourceLoader
import dev.sebastiano.ciacola.core.fonts.SyntheticTtfBuilder
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.DocumentIssue
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.TextStyleOverride
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class GoogleFontEmbedderTest {
    private val temp: Path = Files.createTempDirectory("google-fonts-embed")
    private val cacheDir: Path = temp.resolve("cache")
    private val deckDir: Path = temp.resolve("decks").also { Files.createDirectories(it) }
    private val location = GoogleFontsDeckLocation(deckDir, "talk")
    private val transport = FakeTransport()

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    private fun embedder() = GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, TEST_REVISION), cacheDir))

    private fun deck(id: String = "talk") = DeckDocument(
        id = id,
        defaultTheme = "main",
        themes = mapOf("main" to DeckThemeSpec(typography = mapOf("title" to TextStyleOverride(size = 72.0)))),
        fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf", weight = 400)),
    )

    private fun store(doc: DeckDocument = deck(), validator: ((DeckDocument) -> List<DocumentIssue>)? = null) =
        DeckDocumentStore(initialDocument = doc, initialLoad = DeckLoadState.Loaded, validator = validator)

    private fun deckFontDir(slug: String, loc: GoogleFontsDeckLocation = location): Path = loc.assetsDir.resolve("fonts").resolve(slug)

    @Test
    fun `falls back to raw githubusercontent when jsDelivr fails`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "raw")
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        transport.failing += probe.jsDelivrUrl(fake.family.repoDir, "METADATA.pb")
        transport.statuses[probe.jsDelivrUrl(fake.family.repoDir, fake.fonts.keys.first())] = 503

        val result = embedder().embed(store(), location, listOf(fake.family))

        assertTrue(result.committed)
        val rawRequests = transport.requests.filter { it.startsWith("https://raw.githubusercontent.com/google/fonts/$TEST_REVISION/") }
        assertEquals(setOf("METADATA.pb", "OFL.txt") + fake.fonts.keys, rawRequests.map { java.net.URLDecoder.decode(it.substringAfterLast('/'), Charsets.UTF_8) }.toSet())
        assertTrue(transport.requests.any { it.startsWith("https://cdn.jsdelivr.net/gh/google/fonts@$TEST_REVISION/ofl/testserif/") })
    }

    @Test
    fun `falls back to raw when jsDelivr sends bytes that are not a font`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        fake.serveFrom(transport, "raw")
        val name = fake.fonts.keys.first()
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        transport.files[probe.jsDelivrUrl(fake.family.repoDir, name)] = "<html>Package size exceeded</html>".toByteArray()

        embedder().embed(store(), location, listOf(fake.family))

        assertContentEquals(fake.fonts.getValue(name), Files.readAllBytes(deckFontDir("testserif").resolve(name)))
        assertTrue(probe.rawUrl(fake.family.repoDir, name) in transport.requests)
    }

    @Test
    fun `embeds a family whose substitution table has no lookups`() {
        val table = SyntheticTtfBuilder.buildGsubTable(SyntheticTtfBuilder.GsubSpec())
        // The offset of the lookup list is 0: the font has none, like several Noto families.
        table[8] = 0
        table[9] = 0
        val fake = variableFamily().let { family ->
            FakeFamily(
                family = family.family,
                metadata = family.metadata,
                fonts = family.fonts.keys.associateWith { name ->
                    SyntheticTtfBuilder.buildTtf(
                        familyName = family.family.family,
                        axes = listOf(SyntheticTtfBuilder.AxisSpec("wght", 100f, 400f, 900f)),
                        os2IsItalic = "Italic" in name,
                        extraTables = mapOf("GSUB" to table),
                    )
                },
                licenseName = family.licenseName,
                license = family.license,
            )
        }
        fake.serveFrom(transport, "jsdelivr")

        val result = embedder().embed(store(), location, listOf(fake.family))

        assertTrue(result.committed)
    }

    @Test
    fun `embeds unmodified fonts with the license sidecar and declarations built from the font bytes`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        embedder().embed(store, location, listOf(fake.family))

        val dir = deckFontDir("testserif")
        assertEquals((fake.fonts.keys + "OFL.txt").sorted(), dir.listDirectoryEntries().map { it.name }.sorted())
        fake.fonts.forEach { (name, bytes) -> assertContentEquals(bytes, Files.readAllBytes(dir.resolve(name))) }
        assertContentEquals(fake.license, Files.readAllBytes(dir.resolve("OFL.txt")))
        val added = store.document.fonts.filter { it.family == "Test Serif" }
        // Variable files come first, in METADATA.pb order.
        assertEquals(
            listOf(
                DeckFontDeclaration(family = "Test Serif", src = "fonts/testserif/TestSerif-Italic[wght].ttf", italic = true, variable = true),
                DeckFontDeclaration(family = "Test Serif", src = "fonts/testserif/TestSerif[wght].ttf", variable = true),
            ),
            added,
        )
        assertEquals("Inter", store.document.fonts.first().family)
    }

    @Test
    fun `static fonts get the exact weight and italic flag from their OS2 table`() {
        val fake = staticFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        embedder().embed(store, location, listOf(fake.family))

        assertEquals(
            listOf(
                DeckFontDeclaration(family = "Test Mono", src = "fonts/testmono/TestMono-Regular.ttf", weight = 400),
                DeckFontDeclaration(family = "Test Mono", src = "fonts/testmono/TestMono-BoldItalic.ttf", weight = 700, italic = true),
            ),
            store.document.fonts.filter { it.family == "Test Mono" },
        )
        assertContentEquals(fake.license, Files.readAllBytes(deckFontDir("testmono").resolve("LICENSE.txt")))
    }

    /** A static family with one upright file per entry of [faces]: its name, its weight in `METADATA.pb`, and the one in its `OS/2` table. */
    private fun staticFamilyOf(vararg faces: Triple<String, Int, Int>) = FakeFamily(
        family = catalogFamily("Test Light", "ofl/testlight"),
        metadata = faces.joinToString("\n", prefix = "name: \"Test Light\"\n") { (style, published, _) ->
            "fonts {\n  style: \"normal\"\n  weight: $published\n  filename: \"TestLight-$style.ttf\"\n}"
        },
        fonts = faces.associate { (style, _, os2) ->
            "TestLight-$style.ttf" to SyntheticTtfBuilder.buildTtf(familyName = "Test Light", os2WeightClass = os2)
        },
        licenseName = "OFL.txt",
        license = "SIL OPEN FONT LICENSE Version 1.1\n".toByteArray(),
    )

    @Test
    fun `text of weight 200 draws with ExtraLight when the files have the old light weights`() {
        val fake = staticFamilyOf(
            Triple("Thin", 100, 250),
            Triple("ExtraLight", 200, 275),
            Triple("Light", 300, 300),
            Triple("Regular", 400, 400),
        )
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        embedder().embed(store, location, listOf(fake.family))

        val resolver = DeckFontResolver(
            declarations = store.document.fonts.filter { it.family == "Test Light" },
            resourceLoader = FontResourceLoader { src -> Files.readAllBytes(location.assetsDir.resolve(src)) },
            systemFontLookup = SystemFontLookup { null },
        )
        val drawn = listOf(100, 200, 300, 400).associateWith { weight ->
            resolver.resolveFace("Test Light", FontWeight(weight))?.src?.substringAfterLast('/')
        }
        assertEquals(
            mapOf(
                100 to "TestLight-Thin.ttf",
                200 to "TestLight-ExtraLight.ttf",
                300 to "TestLight-Light.ttf",
                400 to "TestLight-Regular.ttf",
            ),
            drawn,
        )
    }

    @Test
    fun `a font that is not light keeps the weight of its OS2 table`() {
        val fake = staticFamilyOf(Triple("Regular", 400, 400), Triple("Bold", 400, 700))
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        embedder().embed(store, location, listOf(fake.family))

        assertEquals(listOf(400, 700), store.document.fonts.filter { it.family == "Test Light" }.map { it.weight })
    }

    @Test
    fun `a second embed in another deck uses the cache with no network request`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val first = embedder().embed(store(), location, listOf(fake.family))
        assertTrue(first.fonts.single().fromNetwork)
        assertTrue(Files.isRegularFile(cacheDir.resolve("fonts/testserif/${GoogleFontsCache.MANIFEST_NAME}")))
        transport.requests.clear()
        transport.files.clear()

        val other = GoogleFontsDeckLocation(temp.resolve("other").also { Files.createDirectories(it) }, "second")
        val second = embedder().embed(store(deck("second")), other, listOf(fake.family))

        assertEquals(emptyList(), transport.requests)
        assertFalse(second.fonts.single().fromNetwork)
        assertContentEquals(fake.license, Files.readAllBytes(deckFontDir("testserif", other).resolve("OFL.txt")))
    }

    @Test
    fun `a damaged cache file is downloaded again`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        embedder().embed(store(), location, listOf(fake.family))
        val cached = cacheDir.resolve("fonts/testserif").resolve(fake.fonts.keys.first())
        Files.write(cached, byteArrayOf(1, 2, 3))
        transport.requests.clear()

        val result = embedder().embed(store(deck("again")), GoogleFontsDeckLocation(deckDir, "again"), listOf(fake.family))

        assertTrue(result.fonts.single().fromNetwork)
        assertContentEquals(fake.fonts.getValue(fake.fonts.keys.first()), Files.readAllBytes(cached))
    }

    @Test
    fun `undo removes the embed in one step and redo puts it back`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = store()
        val before = store.document

        embedder().embed(store, location, listOf(fake.family), roles = mapOf(FontRole.Display to "Test Serif"))
        val after = store.document

        assertEquals(listOf("Embed font “Test Serif”"), store.undoHistoryLabels())
        store.undo()
        assertEquals(before, store.document)
        store.redo()
        assertEquals(after, store.document)
        // Undo keeps the files, so redo needs no download.
        assertTrue(Files.isDirectory(deckFontDir("testserif")))
    }

    @Test
    fun `a kit maps Display Body and Code roles in one undoable edit`() {
        val serif = variableFamily()
        val mono = staticFamily()
        serif.serveFrom(transport, "jsdelivr")
        mono.serveFrom(transport, "jsdelivr")
        val store = store()

        embedder().embed(
            store,
            location,
            listOf(serif.family, mono.family),
            roles = mapOf(FontRole.Display to "Test Serif", FontRole.Body to "Inter", FontRole.Code to "Test Mono"),
        )

        val typography = store.document.themes.getValue("main").typography
        for (style in listOf("hero", "title", "heading")) assertEquals("Test Serif", typography.getValue(style).font)
        for (style in listOf("subheading", "body", "bodyEmphasis", "callout", "cardTitle", "cardBody", "caption")) {
            assertEquals("Inter", typography.getValue(style).font)
        }
        for (style in listOf("code", "codeEmphasis")) assertEquals("Test Mono", typography.getValue(style).font)
        assertFalse("codeCompact" in typography, "compact code uses the font of Code")
        assertEquals(72.0, typography.getValue("title").size)
        assertEquals(1, store.undoHistoryLabels().size)
        store.undo()
        assertEquals(deck(), store.document)
    }

    @Test
    fun `embedding replaces other declarations of the same family`() {
        val fake = variableFamily(name = "Inter Tight", slug = "intertight")
        fake.serveFrom(transport, "jsdelivr")
        val doc = deck().copy(
            fonts = deck().fonts + DeckFontDeclaration(family = "InterTight", system = true, fallback = "Inter"),
        )
        val store = store(doc)

        embedder().embed(store, location, listOf(fake.family))

        assertEquals(listOf("Inter", "Inter Tight", "Inter Tight"), store.document.fonts.map { it.family })
        assertTrue(store.document.fonts.none { it.system })
    }

    @Test
    fun `network failure leaves neither the deck nor the cache written`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        val name = fake.fonts.keys.last()
        transport.failing += probe.jsDelivrUrl(fake.family.repoDir, name)
        transport.failing += probe.rawUrl(fake.family.repoDir, name)
        val store = store()

        val error = assertFailsWith<GoogleFontsException> { embedder().embed(store, location, listOf(fake.family)) }

        assertEquals(GoogleFontsException.Reason.Network, error.reason)
        assertTrue("cdn.jsdelivr.net" in error.message!! && "raw.githubusercontent.com" in error.message!!)
        assertEquals(deck(), store.document)
        assertEquals(0L, store.revision)
        assertEquals(emptyList(), cacheDir.resolve("fonts").listDirectoryEntries())
        assertFalse(Files.exists(location.assetsDir.resolve("fonts/testserif")))
    }

    @Test
    fun `a failure on the second family removes the first family's deck folder`() {
        val serif = variableFamily()
        val mono = staticFamily()
        serif.serveFrom(transport, "jsdelivr")
        val store = store()

        assertFailsWith<GoogleFontsException> { embedder().embed(store, location, listOf(serif.family, mono.family)) }

        assertEquals(deck(), store.document)
        assertFalse(Files.exists(location.assetsDir))
    }

    @Test
    fun `a rejected edit removes the copied files and leaves an existing folder alone`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val old = deckFontDir("testserif").also { Files.createDirectories(it) }
        Files.writeString(old.resolve("keep.txt"), "older files")
        val refuse: (DeckDocument) -> List<DocumentIssue> = { doc ->
            if (doc.fonts.any { it.family == "Test Serif" }) {
                listOf(DocumentIssue(IssueSeverity.LoadError, "TEST_REFUSED", "<root>/fonts", "Refused for the test."))
            } else {
                emptyList()
            }
        }
        val store = store(validator = refuse)

        val error = assertFailsWith<GoogleFontsException> { embedder().embed(store, location, listOf(fake.family)) }

        assertEquals(GoogleFontsException.Reason.Rejected, error.reason)
        assertEquals(listOf("keep.txt"), old.listDirectoryEntries().map { it.name })
        assertEquals(listOf("testserif"), location.assetsDir.resolve("fonts").listDirectoryEntries().map { it.name })
    }

    @Test
    fun `an existing folder with other files is never replaced so undo still finds its files`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val old = deckFontDir("testserif").also { Files.createDirectories(it) }
        val oldFont = dev.sebastiano.ciacola.core.fonts.SyntheticTtfBuilder.buildTtf(familyName = "Test Serif", os2WeightClass = 700)
        Files.write(old.resolve("TestSerif-Bold.ttf"), oldFont)
        val doc = deck().copy(
            fonts = deck().fonts + DeckFontDeclaration(family = "Test Serif", src = "fonts/testserif/TestSerif-Bold.ttf", weight = 700),
        )
        val store = store(doc)

        val result = embedder().embed(store, location, listOf(fake.family))

        val newDir = deckFontDir("testserif-01234567")
        assertEquals(newDir, result.fonts.single().dir)
        assertTrue(store.document.fonts.filter { it.family == "Test Serif" }.all { it.src!!.startsWith("fonts/testserif-01234567/") })
        assertContentEquals(fake.license, Files.readAllBytes(newDir.resolve("OFL.txt")))
        store.undo()
        assertEquals(doc, store.document)
        assertContentEquals(oldFont, Files.readAllBytes(old.resolve("TestSerif-Bold.ttf")))
        store.redo()
        assertTrue(Files.isRegularFile(newDir.resolve(fake.fonts.keys.first())))

        // A later embed of the same files reuses the new folder.
        val again = embedder().prepare(location, listOf(fake.family))
        assertEquals(newDir, again.fonts.single().dir)
        assertEquals(listOf("testserif", "testserif-01234567"), location.assetsDir.resolve("fonts").listDirectoryEntries().map { it.name }.sorted())
    }

    @Test
    fun `replacing a family keeps its emoji role`() {
        val fake = variableFamily(name = "Noto Emoji", slug = "notoemoji")
        fake.serveFrom(transport, "jsdelivr")
        val doc = deck().copy(
            fonts = deck().fonts + DeckFontDeclaration(family = "Noto Emoji", src = "fonts/NotoEmoji-VariableFont_wght.ttf", variable = true, role = "emoji"),
        )
        val store = store(doc)

        embedder().embed(store, location, listOf(fake.family))

        val emoji = store.document.fonts.filter { it.family == "Noto Emoji" }
        assertEquals(2, emoji.size)
        assertTrue(emoji.all { it.role == DeckFontDeclaration.ROLE_EMOJI && it.src!!.startsWith("fonts/notoemoji/") })
    }

    @Test
    fun `prepare copies without editing the deck and discard removes the copy`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val store = store()

        val prepared = embedder().prepare(location, listOf(fake.family))
        assertTrue(Files.isRegularFile(deckFontDir("testserif").resolve("OFL.txt")))
        assertEquals(deck(), store.document)
        prepared.discard()

        assertFalse(Files.exists(deckFontDir("testserif")))
        assertEquals(deck(), store.document)
    }

    @Test
    fun `discard removes the folders that prepare made and keeps the ones that were there`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        embedder().prepare(location, listOf(fake.family)).discard()
        assertFalse(Files.exists(location.assetsDir), "nothing is left in the deck folder")

        Files.createDirectories(location.assetsDir.resolve("fonts"))
        embedder().prepare(location, listOf(fake.family)).discard()
        assertEquals(emptyList(), location.assetsDir.resolve("fonts").listDirectoryEntries())
    }

    @Test
    fun `a disk error in the deck folder says why without its path`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        Files.createDirectories(location.assetsDir)
        Files.writeString(location.assetsDir.resolve("fonts"), "")

        val error = assertFailsWith<GoogleFontsException> { embedder().embed(store(), location, listOf(fake.family)) }

        assertEquals("Could not create a folder for the fonts. A file is in the place of a folder.", error.message)
    }

    @Test
    fun `a missing license refuses the embed`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        transport.files.keys.removeAll { it.endsWith("/OFL.txt") }

        val error = assertFailsWith<GoogleFontsException> { embedder().embed(store(), location, listOf(fake.family)) }

        assertEquals(GoogleFontsException.Reason.Integrity, error.reason)
        assertEquals(emptyList(), cacheDir.resolve("fonts").listDirectoryEntries())
    }

    @Test
    fun `a file that does not match the GitHub listing is refused`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        fake.serveFrom(transport, "raw")
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        val listing = fake.fonts.entries.joinToString(",") { (name, bytes) ->
            """{"name":"$name","type":"file","size":${bytes.size},"sha":"${"0".repeat(40)}"}"""
        }
        transport.files[probe.listingUrl(fake.family.repoDir)] = "[$listing]".toByteArray()

        val error = assertFailsWith<GoogleFontsException> { embedder().embed(store(), location, listOf(fake.family)) }

        assertEquals(GoogleFontsException.Reason.Integrity, error.reason)
        assertTrue("hash" in error.message!!)
    }

    @Test
    fun `a file that matches the GitHub listing hash is accepted`() {
        val fake = variableFamily()
        fake.serveFrom(transport, "jsdelivr")
        val probe = GoogleFontsSource(transport, TEST_REVISION)
        val files = fake.fonts + ("OFL.txt" to fake.license) + ("METADATA.pb" to fake.metadata.toByteArray())
        val listing = files.entries.joinToString(",") { (name, bytes) ->
            """{"name":"$name","type":"file","size":${bytes.size},"sha":"${GoogleFontsSource.gitBlobSha(bytes)}"}"""
        }
        transport.files[probe.listingUrl(fake.family.repoDir)] = "[$listing]".toByteArray()

        assertTrue(embedder().embed(store(), location, listOf(fake.family)).committed)
    }

    @Test
    fun `the Git blob hash matches git hash-object`() {
        // `printf 'hello\n' | git hash-object --stdin`
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", GoogleFontsSource.gitBlobSha("hello\n".toByteArray()))
    }

    @Test
    fun `the embedder pins downloads to the catalog revision`() {
        val catalog = dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource.catalog
        assertEquals(catalog.source?.revision, GoogleFontEmbedder.revisionOf(catalog))
        assertTrue(Regex("[0-9a-f]{40}").matches(GoogleFontEmbedder.revisionOf(catalog)))
    }
}
