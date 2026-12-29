package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.CiacolaDocumentException.Reason
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** From a deck in separate files to one `.ciacola` document and back. */
@OptIn(ExperimentalPathApi::class)
class CiacolaDocumentFolderTest {
    private lateinit var root: Path
    private lateinit var decks: Path
    private val document: Path get() = root.resolve("talk.ciacola")

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("ciacola-folder")
        decks = Files.createDirectories(root.resolve("decks"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(vararg images: String, fonts: List<String> = emptyList(), id: String = "talk") = DeckDocument(
        id = id,
        title = "Talk",
        fonts = fonts.map { DeckFontDeclaration(family = "Talk Sans", src = it) },
        slides = images.mapIndexed { index, src ->
            SlideSpec(id = "s$index", background = Fill.Image(image = ImageFillSpec(src)), beats = listOf(BeatSpec()))
        },
    )

    private fun file(path: String, content: String = path) {
        val target = decks.resolve(path)
        Files.createDirectories(target.parent)
        Files.writeString(target, content)
    }

    private fun pack(
        deck: DeckDocument,
        name: String = "talk.deck.json",
        overwrite: Boolean = false,
        allowMissing: Boolean = false,
        isBuiltIn: (String, Boolean) -> Boolean = { _, _ -> false },
    ): PackedDeck {
        file(name, CanonicalJson.print(deck))
        val deckFile = decks.resolve(name)
        return packDeck(
            deckFile, Files.readAllBytes(deckFile), deck, document,
            overwrite = overwrite, allowMissing = allowMissing, writtenBy = "1.2.3", isBuiltIn = isBuiltIn,
        )
    }

    private fun tree(folder: Path): Map<String, String> = Files.walk(folder).use { it.toList() }
        .filter { Files.isRegularFile(it) }
        .associate { folder.relativize(it).joinToString("/") to Files.readString(it) }
        .toSortedMap()

    private fun entryNames(): List<String> = CiacolaDocumentReader.open(document).use { it.entryNames }

    @Test
    fun `pack and unpack give the same files`() {
        file("talk.assets/photo.png")
        file("talk.assets/icons/unused.svg")
        file("talk.assets/fonts/talk-sans/TalkSans.ttf")
        file("talk.assets/fonts/talk-sans/OFL.txt")
        file("talk.insights-ignores.json", "{}")
        file("talk.brief.md", "# Brief")
        file("talk.extras/voice/take-1.bin")
        file("talk.extras/manifest.json", "{\"color\":\"red\"}")
        pack(deck("photo.png", fonts = listOf("fonts/talk-sans/TalkSans.ttf")))

        assertEquals(
            listOf(
                "deck.json", "assets/icons/unused.svg", "assets/photo.png", "brief.md", "fonts/talk-sans/OFL.txt",
                "fonts/talk-sans/TalkSans.ttf", "insights-ignores.json", "voice/take-1.bin",
            ),
            entryNames(),
        )
        CiacolaDocumentReader.open(document).use {
            assertEquals("1.2.3", it.manifest.writtenBy)
            assertEquals(mapOf("color" to JsonPrimitive("red")), it.manifest.unknownFields)
        }

        val out = root.resolve("out")
        val unpacked = unpackDeck(document, out)
        assertEquals(out.resolve("talk.deck.json"), unpacked.deckFile)
        assertEquals(listOf("voice/take-1.bin"), unpacked.unknownEntries)
        val extrasManifest = "talk.extras/manifest.json"
        assertEquals(tree(decks) - extrasManifest, tree(out) - extrasManifest)

        // A second trip gives the same document, also for the manifest field.
        val first = Files.readAllBytes(document)
        packDeck(
            unpacked.deckFile, Files.readAllBytes(unpacked.deckFile),
            deck("photo.png", fonts = listOf("fonts/talk-sans/TalkSans.ttf")), document, overwrite = true, writtenBy = "1.2.3",
        )
        assertTrue(first.contentEquals(Files.readAllBytes(document)))
    }

    @Test
    fun `local state is never packed`() {
        file("talk.assets/photo.png")
        file("talk.assets/.DS_Store")
        file("talk.assets/.cache/x.png")
        file(".storyboard/decks/talk/review-comments.json")
        file(".talk.deck.json.sync/journal.json")
        file("other.brief.md")
        pack(deck("photo.png"))
        assertEquals(listOf("deck.json", "assets/photo.png"), entryNames())
    }

    @Test
    fun `the brief of another deck in the folder is never packed`() {
        // The unpacked files of a document are in a folder with this name too.
        decks = Files.createDirectories(root.resolve("deck"))
        file("other.deck.json", CanonicalJson.print(deck(id = "other")))
        file("other.brief.md", "# Other")
        file("talk.brief.md", "# Of the deck with the id talk")
        pack(deck(id = "talk-2"))
        assertEquals(listOf("deck.json"), entryNames())

        file("talk-2.brief.md", "# Mine")
        pack(deck(id = "talk-2"), overwrite = true)
        CiacolaDocumentReader.open(document).use { assertEquals("# Mine", it.readBytes("brief.md").decodeToString()) }
    }

    @Test
    fun `an image of another deck in the folder is never packed`() {
        // The unpacked files of a document are in a folder with this name too.
        decks = Files.createDirectories(root.resolve("deck"))
        file("other.deck.json", CanonicalJson.print(deck(id = "other")))
        file("other.assets/photo.png")
        assertEquals(listOf("image \"photo.png\""), pack(deck("photo.png", id = "talk-2"), allowMissing = true).missing)
        assertEquals(listOf("deck.json"), entryNames())
    }

    @Test
    fun `a hidden image is packed only when the deck uses it from its assets folder`() {
        file("talk.assets/.photo.png")
        file("talk.assets/.other.png")
        file("talk.assets/.DS_Store")
        pack(deck(".photo.png"))
        assertEquals(listOf("deck.json", "assets/.photo.png"), entryNames())
        val out = root.resolve("out")
        unpackDeck(document, out)
        assertEquals("talk.assets/.photo.png", Files.readString(out.resolve("talk.assets/.photo.png")))

        // Beside the deck file, such a name is more likely a private file.
        file(".secret.png")
        val error = assertFailsWith<CiacolaDocumentException> { pack(deck(".secret.png"), overwrite = true) }
        assertEquals(Reason.MissingFiles, error.reason)
    }

    @Test
    fun `the files beside a deck are found when its ending has capital letters`() {
        file("copy.assets/photo.png")
        file("copy.insights-ignores.json", "{}")
        file("copy.extras/voice/take-1.bin")
        pack(deck("photo.png"), name = "copy.DECK.JSON")
        assertEquals(listOf("deck.json", "assets/photo.png", "insights-ignores.json", "voice/take-1.bin"), entryNames())
    }

    @Test
    fun `an image next to the deck file is packed and found after unpacking`() {
        file("pictures/photo.png")
        file("fonts/TalkSans.ttf")
        pack(deck("pictures/photo.png", fonts = listOf("fonts/TalkSans.ttf")))
        assertEquals(listOf("deck.json", "assets/pictures/photo.png", "fonts/TalkSans.ttf"), entryNames())
        val out = root.resolve("out")
        unpackDeck(document, out)
        assertTrue(Files.isRegularFile(out.resolve("talk.assets/pictures/photo.png")))
        assertTrue(Files.isRegularFile(out.resolve("talk.assets/fonts/TalkSans.ttf")))
    }

    @Test
    fun `a path with dot folders is packed under its plain name`() {
        file("talk.assets/photo.png")
        file("pictures/beside.png")
        file("fonts/TalkSans.ttf")
        val sources = arrayOf("./photo.png", "pictures/./beside.png", "pictures/../pictures//beside.png")
        val packed = pack(deck(*sources, fonts = listOf("./fonts/TalkSans.ttf")))
        assertEquals(emptyList(), packed.missing)
        assertEquals(
            listOf("deck.json", "assets/photo.png", "assets/pictures/beside.png", "fonts/TalkSans.ttf"),
            entryNames(),
        )
    }

    @Test
    fun `a renamed deck file is unpacked under its id`() {
        file("copy.assets/photo.png")
        file("copy.insights-ignores.json", "{}")
        pack(deck("photo.png"), name = "copy.deck.json")
        val out = root.resolve("out")
        unpackDeck(document, out)
        assertEquals(setOf("talk.assets/photo.png", "talk.deck.json", "talk.insights-ignores.json"), tree(out).keys)
    }

    @Test
    fun `an image whose path names the assets folder of a renamed deck is found after unpacking`() {
        file("copy.assets/photo.png")
        val src = "copy.assets/photo.png"
        val packed = pack(deck(src), name = "copy.deck.json")
        assertEquals(emptyList(), packed.missing)
        val out = root.resolve("out")
        unpackDeck(document, out)
        // The stage looks in the assets folder first, and then beside the deck.
        val places = listOf(out.resolve("talk.assets").resolve(src), out.resolve(src))
        assertTrue(places.any { Files.isRegularFile(it) }, "${tree(out).keys}")

        // Packing the unpacked deck again adds nothing.
        val names = entryNames()
        val deckFile = out.resolve("talk.deck.json")
        packDeck(deckFile, Files.readAllBytes(deckFile), deck(src), document, overwrite = true, writtenBy = "1.2.3")
        assertEquals(names, entryNames())
    }

    @Test
    fun `missing files are all named`() {
        val deck = deck("gone.png", "built-in.png", fonts = listOf("fonts/Gone.ttf"))
        val builtIn = { src: String, _: Boolean -> src == "built-in.png" }
        val error = assertFailsWith<CiacolaDocumentException> { pack(deck, isBuiltIn = builtIn) }
        assertEquals(Reason.MissingFiles, error.reason)
        assertTrue("image \"gone.png\"" in error.message, error.message)
        assertTrue("font \"fonts/Gone.ttf\" (Talk Sans)" in error.message, error.message)
        assertFalse("built-in.png" in error.message, error.message)
        assertFalse(Files.exists(document))

        val packed = pack(deck, allowMissing = true, isBuiltIn = builtIn)
        assertEquals(2, packed.missing.size)
        assertEquals(listOf("deck.json"), entryNames())
    }

    @Test
    fun `a file outside the folder of the deck is not packed`() {
        val secret = Files.writeString(root.resolve("secret.png"), "secret")
        for (src in listOf("../secret.png", "./../secret.png", "pictures/../../secret.png", secret.toString())) {
            assertEquals(Reason.MissingFiles, assertFailsWith<CiacolaDocumentException>(src) { pack(deck(src)) }.reason)
        }

        file("talk.assets/photo.png")
        Files.createSymbolicLink(decks.resolve("talk.assets/link.png"), secret)
        val error = assertFailsWith<CiacolaDocumentException> { pack(deck("photo.png")) }
        assertEquals(Reason.UnsafeName, error.reason)
        assertTrue("link.png" in error.message, error.message)
    }

    @Test
    fun `an id that is no file name cannot leave the folder`() {
        assertEquals(Reason.UnsafeName, assertFailsWith<CiacolaDocumentException> { pack(deck(id = "../talk")) }.reason)

        val bytes = CanonicalJson.print(deck(id = "../talk")).encodeToByteArray()
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(CiacolaDocumentEntry.ofBytes("deck.json", bytes)))
        val out = root.resolve("out")
        assertEquals(Reason.UnsafeName, assertFailsWith<CiacolaDocumentException> { unpackDeck(document, out) }.reason)
        assertFalse(Files.exists(out))
    }

    @Test
    fun `unpack replaces files only when asked and names the files it leaves`() {
        file("talk.assets/photo.png", "new")
        pack(deck("photo.png"))
        val out = root.resolve("out")
        Files.createDirectories(out.resolve("talk.assets"))
        Files.writeString(out.resolve("talk.assets/photo.png"), "old")
        Files.writeString(out.resolve("talk.assets/mine.png"), "mine")
        val before = tree(out)

        assertEquals(Reason.AlreadyExists, assertFailsWith<CiacolaDocumentException> { unpackDeck(document, out) }.reason)
        assertEquals(before, tree(out))

        val unpacked = unpackDeck(document, out, overwrite = true)
        assertEquals("new", Files.readString(out.resolve("talk.assets/photo.png")))
        assertEquals("mine", Files.readString(out.resolve("talk.assets/mine.png")))
        assertEquals(listOf(out.resolve("talk.assets/mine.png")), unpacked.leftInPlace)
    }

    @Test
    fun `a damaged document leaves nothing behind`() {
        file("talk.assets/photo.png", "picture")
        pack(deck("photo.png"))
        val bytes = Files.readAllBytes(document)
        bytes[String(bytes, Charsets.ISO_8859_1).indexOf("picture")] = 'P'.code.toByte()
        Files.write(document, bytes)
        val out = root.resolve("out")
        assertEquals(Reason.Damaged, assertFailsWith<CiacolaDocumentException> { unpackDeck(document, out) }.reason)
        assertFalse(Files.exists(out))
    }

    @Test
    fun `a failed move leaves no temporary folder`() {
        pack(deck())
        val out = root.resolve("out")
        val noMove = object : AtomicFileOps by NativeAtomicFileOps {
            override fun moveToNewFile(from: Path, to: Path): Unit = throw IOException("No move")
            override fun atomicMove(from: Path, to: Path): Unit = throw IOException("No move")
        }
        assertFailsWith<IOException> { unpackDeck(document, out, fileOps = noMove) }
        assertFalse(Files.exists(out))
    }
}
