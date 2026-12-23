package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * A deck opened through a symbolic link is saved to the file the link points to, and a deck that is
 * not valid UTF-8 is a load error instead of being opened, and later saved, with replaced characters.
 */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncLinksAndEncodingTest {
    private lateinit var root: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-links-encoding")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun makeDoc(title: String): DeckDocument = DeckDocument(
        id = "sync-test",
        title = title,
        slides = listOf(
            SlideSpec(
                id = "s0",
                beats = listOf(BeatSpec()),
                nodes = listOf(NodeSpec(id = "h", text = TextPayload(value = RichTextValue.Plain(title)))),
            ),
        ),
    )

    private fun openSync(target: Path, store: DeckDocumentStore) =
        DeckFileSync(targetFile = target, recoveryRootDir = root.resolve("recovery"), store = store)

    private fun assertSavesThroughLink(linkTarget: (link: Path, real: Path) -> Path) = runBlocking {
        val real = Files.createDirectories(root.resolve("real")).resolve("talk.deck.json")
        val link = Files.createDirectories(root.resolve("decks")).resolve("talk.deck.json")
        Files.writeString(real, CanonicalJson.print(makeDoc("V1")))
        Files.createSymbolicLink(link, linkTarget(link, real))

        val store = DeckDocumentStore()
        val sync = openSync(link, store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            for (title in listOf("V2", "V3")) {
                assertTrue(store.edit { makeDoc(title) })
                assertEquals(SyncState.Saved, sync.flushNow())
                assertTrue(Files.isSymbolicLink(link), "saving $title replaced the link")
                assertEquals(CanonicalJson.print(makeDoc(title)), Files.readString(real))
            }
        } finally {
            sync.close()
        }
    }

    @Test
    fun savingThroughARelativeLinkUpdatesTheRealFile() =
        assertSavesThroughLink { link, real -> link.parent.relativize(real) }

    @Test
    fun savingThroughAnAbsoluteLinkUpdatesTheRealFile() =
        assertSavesThroughLink { _, real -> real.toAbsolutePath() }

    @Test
    fun aDeckThatIsNotUtf8IsALoadErrorAndIsNotRewritten() = runBlocking {
        val target = root.resolve("latin.deck.json")
        val latinBytes = CanonicalJson.print(makeDoc("Caff\u00E8")).toByteArray(Charsets.ISO_8859_1)
        Files.write(target, latinBytes)

        val sync = openSync(target, DeckDocumentStore())
        try {
            val load = assertIs<DeckLoadState.Invalid>(sync.open())
            assertEquals(listOf("INVALID_UTF8"), load.errors.map { it.code })
            sync.flushNow()
            assertContentEquals(latinBytes, Files.readAllBytes(target))
        } finally {
            sync.close()
        }
    }

    @Test
    fun anExternalChangeThatIsNotUtf8DoesNotReplaceTheOpenDeck() = runBlocking {
        val target = root.resolve("latin-external.deck.json")
        Files.writeString(target, CanonicalJson.print(makeDoc("V1")))
        val store = DeckDocumentStore()
        val sync = openSync(target, store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())

            val incoming = root.resolve("incoming.tmp")
            Files.write(incoming, CanonicalJson.print(makeDoc("Caff\u00E8 V2")).toByteArray(Charsets.ISO_8859_1))
            Files.move(incoming, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            sync.pollExternalChangesNow()

            assertIs<SyncState.ExternalInvalid>(store.sync)
            assertEquals("V1", store.document.title)
        } finally {
            sync.close()
        }
    }

    @Test
    fun theUtf8ErrorPointsAtTheFirstBadByte() {
        val bytes = "{\n  \"\u00E8\": \"".toByteArray(Charsets.UTF_8) + 0xE8.toByte() + "\"\n}".toByteArray(Charsets.UTF_8)

        val issue = assertIs<DeckDecodeResult.Failure>(decodeDeckBytes(bytes)).errors.single()

        assertEquals(2, issue.line)
        assertEquals(9, issue.column)
    }
}
