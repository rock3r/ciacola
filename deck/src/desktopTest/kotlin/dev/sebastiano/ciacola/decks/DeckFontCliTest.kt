package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontEmbedder
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsCache
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsHttpStatusException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsTransport
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingRegister
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.render.documentFontFile
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalPathApi::class)
class DeckFontCliTest {
    private val temp: Path = Files.createTempDirectory("ciacola-font-cli")
    private val catalog = GoogleFontsCatalogResource.catalog
    private val defaultEmbedderFactory = DeckFontCli.embedderFactory

    @AfterTest
    fun cleanUp() {
        DeckFontCli.embedderFactory = defaultEmbedderFactory
        temp.deleteRecursively()
    }

    private data class Result(val code: Int, val out: String, val err: String)

    private fun run(vararg args: String): Result {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = DeckFontCli.run(arrayOf(*args), PrintStream(out, true, "UTF-8"), PrintStream(err, true, "UTF-8"))
        return Result(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8))
    }

    private fun runJson(vararg args: String): JsonObject {
        val result = run(*args, "--json")
        assertEquals(0, result.code, "stderr: ${result.err}")
        return Json.parseToJsonElement(result.out).jsonObject
    }

    // ---------------------------------------------------------------------------------------------
    // Argument parsing
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `parses every search flag`() {
        val options = DeckFontCli.parse(
            arrayOf(
                "--font-search", "--query=grotesk", "--role=Body", "--category=sans,serif", "--archetypes=slab,Sans",
                "--variable-only", "--min-axes=2", "--register=distinct", "--limit=7", "--json",
            ),
        )
        assertEquals(DeckFontCli.Mode.Search, options.mode)
        assertEquals("grotesk", options.query)
        assertEquals(FontRole.Body, options.role)
        assertEquals(setOf("sans", "serif"), options.categories.map { it.code }.toSet())
        assertEquals(setOf("Slab", "Sans"), options.archetypes.map { it.name }.toSet())
        assertTrue(options.variableOnly)
        assertEquals(2, options.minAxes)
        assertEquals(PairingRegister.Distinct, options.register)
        assertEquals(7, options.limit)
        assertTrue(options.jsonOutput)
    }

    @Test
    fun `parses pair anchors and exclusions`() {
        val options = DeckFontCli.parse(
            arrayOf("--font-pair", "--display=Fraunces", "--code=/fonts/Mono.ttf", "--exclude=Inter, Roboto", "--exclude=Lato"),
        )
        assertEquals(mapOf(FontRole.Display to "Fraunces", FontRole.Code to "/fonts/Mono.ttf"), options.anchors)
        assertEquals(listOf("Inter", "Roboto", "Lato"), options.exclude)
        assertTrue(DeckFontCli.looksLikePath("/fonts/Mono.ttf"))
        assertTrue(DeckFontCli.looksLikePath("Mono.OTF"))
        assertFalse(DeckFontCli.looksLikePath("JetBrains Mono"))
    }

    @Test
    fun `rejects bad arguments with a clear message`() {
        fun message(vararg args: String) = assertFailsWith<IllegalArgumentException> { DeckFontCli.parse(arrayOf(*args)) }.message.orEmpty()

        assertTrue("Unknown flag" in message("--font-search", "--colour=red"))
        assertTrue("does not work with --font-search" in message("--font-search", "--exclude=Inter"))
        assertTrue("familiar, balanced or distinct" in message("--font-search", "--register=wild"))
        assertTrue("display, body or code" in message("--font-search", "--role=caption"))
        assertTrue("Unknown category" in message("--font-search", "--category=gothic"))
        assertTrue("Unknown archetype" in message("--font-search", "--archetypes=blackletter"))
        assertTrue("at least 0" in message("--font-search", "--min-axes=-1"))
        assertTrue("whole number" in message("--font-search", "--limit=many"))
        assertTrue("Conflicting" in message("--font-search", "--font-pair"))
        assertTrue("Lock one or two" in message("--font-pair"))
        assertTrue("at most two" in message("--font-pair", "--display=Fraunces", "--body=Inter", "--code=Fira Code"))
        assertTrue("--deck" in message("--font-embed", "--display=Fraunces"))
        assertTrue("Name the families" in message("--font-embed", "--deck=talk"))
        assertTrue("--apply-theme needs" in message("--font-embed", "--deck=talk", "--families=Fraunces", "--apply-theme"))
        assertTrue("looks like a file path" in message("--font-embed", "--deck=talk", "--display=fonts/My.ttf"))
    }

    @Test
    fun `errors exit 1 on stderr`() {
        val register = run("--font-pair", "--display=Fraunces", "--register=wild")
        assertEquals(1, register.code)
        assertTrue(register.err.startsWith("Error: Unknown register"), register.err)

        val unknown = run("--font-pair", "--display=Definitely Not A Font")
        assertEquals(1, unknown.code)
        assertTrue("not in the Google Fonts catalog" in unknown.err, unknown.err)

        val missingFile = run("--font-pair", "--body=${temp.resolve("missing.ttf")}")
        assertEquals(1, missingFile.code)
        assertTrue("does not exist" in missingFile.err, missingFile.err)

        val notAFont = temp.resolve("broken.ttf").also { Files.writeString(it, "not a font") }
        val broken = run("--font-pair", "--body=$notAFont")
        assertEquals(1, broken.code)
        assertTrue("not a readable font" in broken.err, broken.err)

        val badExclude = run("--font-pair", "--display=Fraunces", "--exclude=Nope Sans")
        assertEquals(1, badExclude.code)
        assertTrue("--exclude" in badExclude.err, badExclude.err)
    }

    // ---------------------------------------------------------------------------------------------
    // Search
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `search JSON has a stable schema and honors the filters`() {
        val report = runJson("--font-search", "--role=body", "--variable-only", "--min-axes=2", "--limit=5")
        assertEquals("ciacola.fontSearch", report["schema"]?.jsonPrimitive?.content)
        assertEquals(1, report["version"]?.jsonPrimitive?.int)
        assertEquals(catalog.source?.revision, report["catalogRevision"]?.jsonPrimitive?.content)
        val query = report.getValue("query").jsonObject
        assertEquals("body", query["role"]?.jsonPrimitive?.content)
        assertEquals(5, query["limit"]?.jsonPrimitive?.int)
        val families = report.getValue("families").jsonArray.map { it.jsonObject }
        assertEquals(5, families.size)
        assertTrue((report["total"]?.jsonPrimitive?.int ?: 0) >= families.size)
        val keys = setOf(
            "family", "slug", "repoDir", "license", "categories", "archetype", "pairingCategory", "popularityRank",
            "overuse", "variable", "italic", "weights", "weightRange", "axes", "roles",
        )
        for (family in families) {
            assertEquals(keys, family.keys)
            assertTrue(family["variable"]!!.jsonPrimitive.boolean)
            assertTrue(family.getValue("axes").jsonArray.size >= 2)
            assertTrue("body" in family.getValue("roles").jsonArray.map { it.jsonPrimitive.content })
        }
    }

    @Test
    fun `distinct register moves overused families after fresher ones`() {
        val familiar = DeckFontCli.search(catalog, DeckFontCli.parse(arrayOf("--font-search", "--role=body", "--register=familiar")))
        val distinct = DeckFontCli.search(catalog, DeckFontCli.parse(arrayOf("--font-search", "--role=body", "--register=distinct")))
        assertEquals(familiar.toSet(), distinct.toSet())
        assertTrue(familiar.first().popularityRank != null && familiar.first().popularityRank!! <= 20)
        val firstOverused = distinct.indexOfFirst { catalog.pairingCandidates().first { c -> c.key == it.key }.overuse > 0f }
        val lastFresh = distinct.indexOfLast { catalog.pairingCandidates().first { c -> c.key == it.key }.overuse == 0f }
        assertTrue(firstOverused > lastFresh, "Overused families must come after fresh ones")

        val exact = DeckFontCli.search(catalog, DeckFontCli.parse(arrayOf("--font-search", "--query=inter", "--register=distinct")))
        assertEquals("Inter", exact.first().family)
    }

    @Test
    fun `search prints a readable list`() {
        val result = run("--font-search", "--query=fraunces")
        assertEquals(0, result.code, result.err)
        assertTrue(result.out.lines().first().endsWith("showing 1."), result.out)
        assertTrue("Fraunces" in result.out && "OFL-1.1" in result.out, result.out)
    }

    // ---------------------------------------------------------------------------------------------
    // Pair
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `pair JSON has a stable schema and keeps the locked font`() {
        val report = runJson("--font-pair", "--display=Fraunces", "--register=distinct", "--limit=3")
        assertEquals("ciacola.fontPair", report["schema"]?.jsonPrimitive?.content)
        assertEquals(1, report["version"]?.jsonPrimitive?.int)
        assertEquals("distinct", report["register"]?.jsonPrimitive?.content)
        val kits = report.getValue("kits").jsonArray.map { it.jsonObject }
        assertEquals(3, kits.size)
        assertEquals(listOf(1, 2, 3), kits.map { it["rank"]!!.jsonPrimitive.int })
        for (kit in kits) {
            val choices = kit.getValue("choices").jsonArray.map { it.jsonObject }
            assertEquals(listOf("display", "body", "code"), choices.map { it["role"]!!.jsonPrimitive.content })
            val display = choices.first()
            assertEquals("Fraunces", display["family"]!!.jsonPrimitive.content)
            assertTrue(display["locked"]!!.jsonPrimitive.boolean)
            assertEquals(
                setOf("role", "family", "locked", "source", "slug", "license", "archetype", "variable", "score", "rationale", "warnings"),
                display.keys,
            )
            assertFalse(choices[1]["locked"]!!.jsonPrimitive.boolean)
        }
    }

    @Test
    fun `pair never suggests an excluded family`() {
        fun companions(vararg extra: String): Set<String> = runJson("--font-pair", "--display=Fraunces", "--limit=10", *extra)
            .getValue("kits").jsonArray
            .flatMap { kit -> kit.jsonObject.getValue("choices").jsonArray.map { it.jsonObject } }
            .filterNot { it["locked"]!!.jsonPrimitive.boolean }
            .map { it["family"]!!.jsonPrimitive.content }
            .toSet()

        val before = companions()
        assertTrue(before.size >= 2, "Expected several companions: $before")
        val excluded = before.take(2)
        val after = companions("--exclude=${excluded.joinToString(",")}")
        assertTrue(after.isNotEmpty())
        assertTrue(after.none { it in excluded }, "Excluded $excluded but got $after")
    }

    @Test
    fun `variable only pairs suggest variable families only`() {
        val choices = runJson("--font-pair", "--body=Inter", "--variable-only", "--limit=5")
            .getValue("kits").jsonArray
            .flatMap { kit -> kit.jsonObject.getValue("choices").jsonArray.map { it.jsonObject } }
            .filterNot { it["locked"]!!.jsonPrimitive.boolean }
        assertTrue(choices.isNotEmpty())
        assertTrue(choices.all { it["variable"]!!.jsonPrimitive.boolean })
    }

    @Test
    fun `pair prints readable kits`() {
        val result = run("--font-pair", "--display=Fraunces", "--limit=2")
        assertEquals(0, result.code, result.err)
        assertTrue("Kit 1" in result.out && "Kit 2" in result.out, result.out)
        assertTrue("Fraunces  (locked" in result.out, result.out)
    }

    // ---------------------------------------------------------------------------------------------
    // Embed
    // ---------------------------------------------------------------------------------------------

    /** Serves one catalog family from the jsDelivr URLs; every other URL is a 404. Never touches the network. */
    private class FakeTransport(private val files: Map<String, ByteArray>) : GoogleFontsTransport {
        val requests = mutableListOf<String>()

        override fun get(url: String, maxBytes: Long): ByteArray {
            requests += url
            return files[url] ?: throw GoogleFontsHttpStatusException(url, 404)
        }
    }

    private fun fakeTransportFor(familyName: String): FakeTransport {
        val family = assertNotNull(catalog.family(familyName))
        val source = GoogleFontsSource(GoogleFontsTransport { _, _ -> ByteArray(0) }, GoogleFontEmbedder.revisionOf(catalog))
        val fontName = "${familyName.replace(" ", "")}[wght].ttf"
        val fontBytes = assertNotNull(javaClass.classLoader.getResourceAsStream("fonts/GoogleSans-VariableFont_GRAD_opsz_wght.ttf")).use { it.readBytes() }
        val metadata = """
            name: "$familyName"
            license: "OFL"
            fonts {
              name: "$familyName"
              style: "normal"
              weight: 400
              filename: "$fontName"
            }
        """.trimIndent()
        return FakeTransport(
            mapOf(
                source.jsDelivrUrl(family.repoDir, "METADATA.pb") to metadata.toByteArray(),
                source.jsDelivrUrl(family.repoDir, fontName) to fontBytes,
                source.jsDelivrUrl(family.repoDir, "OFL.txt") to "SIL OPEN FONT LICENSE Version 1.1\n".toByteArray(),
            ),
        )
    }

    private fun writeDeck(): Path {
        val deck = temp.resolve("decks").also { Files.createDirectories(it) }.resolve("talk.deck.json")
        Files.writeString(
            deck,
            """
            {
              "format": 1,
              "id": "talk",
              "title": "Talk",
              "defaultTheme": "dark",
              "themes": {
                "dark": {
                  "preset": "stageDark",
                  "colors": { "background": "#0B0D12", "foreground": "#F4F1EA" },
                  "typography": { "title": { "size": 72 } }
                }
              },
              "slides": [
                {
                  "id": "s1",
                  "title": "Hello",
                  "nodes": [
                    {
                      "id": "s1:title",
                      "frame": { "x": 128, "y": 340, "w": 1664, "h": 180 },
                      "text": { "value": "Hello", "style": "title" }
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        return deck
    }

    @Test
    fun `embed writes canonical deck, copies files and license, and sets theme roles`() {
        val transport = fakeTransportFor("Fraunces")
        val cache = temp.resolve("cache")
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(c)), cache))
        }
        val deck = writeDeck()

        val report = runJson("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme")
        assertEquals("ciacola.fontEmbed", report["schema"]?.jsonPrimitive?.content)
        assertEquals(1, report["version"]?.jsonPrimitive?.int)
        assertTrue(report["changed"]!!.jsonPrimitive.boolean)
        assertEquals("dark", report["theme"]?.jsonPrimitive?.content)
        val font = report.getValue("fonts").jsonArray.single().jsonObject
        assertEquals("Fraunces", font["family"]!!.jsonPrimitive.content)
        assertTrue(font["downloaded"]!!.jsonPrimitive.boolean)
        val folder = font["folder"]!!.jsonPrimitive.content
        assertTrue(folder.startsWith("fonts/fraunces"), folder)
        assertTrue(transport.requests.all { it.startsWith("https://") && "google/fonts" in it })

        val assets = deck.resolveSibling("talk.assets")
        assertTrue(Files.isRegularFile(assets.resolve(folder).resolve("Fraunces[wght].ttf")))
        assertTrue(Files.isRegularFile(assets.resolve(folder).resolve("OFL.txt")))

        val text = Files.readString(deck)
        val decoded = DeckDocumentCodec.decode(text)
        val document = assertNotNull((decoded as? DeckDecodeResult.Success)?.document, "Deck must decode: $decoded")
        assertEquals(CanonicalJson.print(document), text, "The deck must be byte-for-byte canonical")
        assertEquals(listOf("Fraunces"), document.fonts.map { it.family })
        val typography = document.themes.getValue("dark").typography
        for (style in listOf("hero", "title", "heading")) {
            assertEquals("Fraunces", typography[style]?.font, style)
        }
        assertEquals(72.0, typography["title"]?.size)

        val lintOut = ByteArrayOutputStream()
        val previous = System.out
        val lintCode = try {
            System.setOut(PrintStream(lintOut, true, "UTF-8"))
            DeckAgentCli.runCli(arrayOf("--lint", "--deck=$deck", "--insights=off", "--json"))
        } finally {
            System.setOut(previous)
        }
        assertEquals(0, lintCode, lintOut.toString(StandardCharsets.UTF_8))

        // A second run reuses the cache and the folder and leaves the deck as it is.
        val requestsBefore = transport.requests.size
        val again = runJson("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme")
        assertFalse(again["changed"]!!.jsonPrimitive.boolean)
        assertEquals(requestsBefore, transport.requests.size)
        assertEquals(text, Files.readString(deck))
    }

    @Test
    fun `embed into a renamed deck file puts the fonts where the deck loads them`() {
        val transport = fakeTransportFor("Fraunces")
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(c)), temp.resolve("cache")))
        }
        val deck = writeDeck().let { Files.move(it, it.resolveSibling("talk-final.deck.json")) }

        runJson("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme")

        val document = assertNotNull((DeckDocumentCodec.decode(Files.readString(deck)) as? DeckDecodeResult.Success)?.document)
        val src = assertNotNull(document.fonts.single().src)
        assertNotNull(documentFontFile(document, deck.parent.toString(), src), "Studio and the exports must find $src")
    }

    @Test
    fun `embed into a renamed deck uses the assets folder that has its images`() {
        val transport = fakeTransportFor("Fraunces")
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(c)), temp.resolve("cache")))
        }
        val deck = writeDeck().let { Files.move(it, it.resolveSibling("talk-2026.deck.json")) }
        val assets = Files.createDirectories(deck.resolveSibling("talk-2026.assets"))

        val report = runJson("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme")

        assertEquals(assets.toAbsolutePath().normalize().toString(), report["assetsDir"]?.jsonPrimitive?.content)
        val document = assertNotNull((DeckDocumentCodec.decode(Files.readString(deck)) as? DeckDecodeResult.Success)?.document)
        val src = assertNotNull(document.fonts.single().src)
        assertTrue(Files.isRegularFile(assets.resolve(src)), "$src must be in $assets")
        assertFalse(Files.exists(deck.resolveSibling("talk.assets")), "no second assets folder appears")
    }

    @Test
    fun `embed refuses an unknown family before it downloads`() {
        val transport = fakeTransportFor("Fraunces")
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(c)), temp.resolve("cache")))
        }
        val deck = writeDeck()
        val before = Files.readString(deck)

        val result = run("--font-embed", "--deck=$deck", "--families=Nope Sans")
        assertEquals(1, result.code)
        assertTrue("not in the Google Fonts catalog" in result.err, result.err)
        assertTrue(transport.requests.isEmpty())
        assertEquals(before, Files.readString(deck))

        val badTheme = run("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme", "--theme=sepia")
        assertEquals(1, badTheme.code)
        assertTrue("Unknown theme 'sepia'" in badTheme.err, badTheme.err)
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `embed refuses a theme that it would not change`() {
        val transport = fakeTransportFor("Fraunces")
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(c)), temp.resolve("cache")))
        }
        val deck = writeDeck()
        val before = Files.readString(deck)

        val result = run("--font-embed", "--deck=$deck", "--display=Fraunces", "--theme=dark")
        assertEquals(1, result.code, result.out)
        assertTrue("--theme needs --apply-theme" in result.err, result.err)
        assertTrue(transport.requests.isEmpty())
        assertEquals(before, Files.readString(deck))
    }

    @Test
    fun `embed says why a deck does not load`() {
        val deck = temp.resolve("broken.deck.json")
        Files.writeString(deck, """{ "format": 1, "id": "broken", "slides": [ { "id": "a" }, { "id": "a" } ] }""")
        val broken = run("--font-embed", "--deck=$deck", "--display=Fraunces")
        assertEquals(1, broken.code)
        assertTrue(broken.err.startsWith("Error: $deck does not load:"), broken.err)
        assertTrue("DUPLICATE_SLIDE_ID" in broken.err, broken.err)

        Files.writeString(deck, """{ "format": 99, "id": "broken", "slides": [] }""")
        val newer = run("--font-embed", "--deck=$deck", "--display=Fraunces")
        assertEquals(1, newer.code)
        assertTrue("Deck format version 99 is newer" in newer.err, newer.err)
    }

    @Test
    fun `embed refuses to overwrite a deck that changed during the download`() {
        val transport = fakeTransportFor("Fraunces")
        val deck = writeDeck()
        // Someone saves the deck while the font file downloads.
        val edited = Files.readString(deck).replace("\"Hello\"", "\"Hello again\"")
        val racing = GoogleFontsTransport { url, maxBytes ->
            if (url.endsWith(".ttf")) Files.writeString(deck, edited)
            transport.get(url, maxBytes)
        }
        DeckFontCli.embedderFactory = { c ->
            GoogleFontEmbedder(GoogleFontsCache(GoogleFontsSource(racing, GoogleFontEmbedder.revisionOf(c)), temp.resolve("cache")))
        }

        val result = run("--font-embed", "--deck=$deck", "--display=Fraunces", "--apply-theme")
        assertEquals(1, result.code, result.out)
        assertTrue("changed on disk" in result.err, result.err)
        assertTrue(transport.requests.any { it.endsWith(".ttf") }, "The download must have run")
        assertEquals(edited, Files.readString(deck), "The concurrent edit must survive")
        val fonts = deck.resolveSibling("talk.assets").resolve("fonts")
        val left = if (Files.isDirectory(fonts)) Files.list(fonts).use { it.toList() } else emptyList()
        assertTrue(left.isEmpty(), "The font folders this run prepared must be removed: $left")
    }

    @Test
    fun `pair scores use a decimal point in every locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.ITALY)
        val result = try {
            run("--font-pair", "--display=Fraunces", "--limit=1")
        } finally {
            Locale.setDefault(previous)
        }
        assertEquals(0, result.code, result.err)
        assertTrue(Regex("""\(score \d+\.\d{3}\)""").containsMatchIn(result.out), result.out)
    }
}
