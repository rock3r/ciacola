package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

/** The copies of a deck are found again after its file was renamed or moved. */
@OptIn(ExperimentalPathApi::class)
class RecoveryCopiesOfOtherPathsTest {
    private lateinit var root: Path
    private lateinit var recovery: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("recovery-other-paths")
        recovery = root.resolve("recovery")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deckText(id: String, title: String) =
        CanonicalJson.print(DeckDocument(id = id, title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec())))))

    private fun deckFile(folder: String, name: String, text: String): Path =
        Files.writeString(Files.createDirectories(root.resolve(folder)).resolve(name), text)

    private suspend fun copyOf(deckFile: Path): Path {
        val sync = DeckFileSync(deckFile, recovery, DeckDocumentStore())
        return sync.use {
            it.open()
            it.saveRecoveryCopy().getOrThrow()
        }
    }

    private suspend fun otherCopiesOf(deckFile: Path): List<OtherPathRecoveryCopy> =
        DeckFileSync(deckFile, recovery, DeckDocumentStore()).use {
            it.open()
            it.recoveryCopiesOfOtherPaths()
        }

    @Test
    fun aMovedAndRenamedDeckFindsItsCopiesByItsId() = runBlocking {
        val before = deckFile("drafts", "talk.deck.json", deckText("my-talk", "Talk"))
        val copy = copyOf(before)
        copyOf(deckFile("drafts", "other.deck.json", deckText("other-talk", "Other")))
        val after = Files.move(before, Files.createDirectories(root.resolve("final")).resolve("keynote.deck.json"))
        val own = copyOf(after)

        assertEquals(listOf(OtherPathRecoveryCopy(copy, "talk.deck.json", root.resolve("drafts").toString())), otherCopiesOf(after))
        DeckFileSync(after, recovery, DeckDocumentStore()).use {
            assertEquals(listOf(own), it.listRecoveryCopies(), "the path file is not a copy")
        }
    }

    @Test
    fun aFolderOfAnOlderVersionHasOnlyTheFileName() = runBlocking {
        val folder = Files.createDirectories(recovery.resolve("draft-0123abcd"))
        val copy = Files.writeString(folder.resolve("1-manual.deck.json"), deckText("my-talk", "Old"))

        val deck = deckFile("final", "talk.deck.json", deckText("my-talk", "Talk"))
        assertEquals(listOf(OtherPathRecoveryCopy(copy, "draft.deck.json", null)), otherCopiesOf(deck))
    }

    @Test
    fun theCopiesAreFoundWhenTheDeckFileIsDamaged() = runBlocking {
        val copy = copyOf(deckFile("drafts", "talk.deck.json", deckText("my-talk", "Talk")))
        val damaged = deckFile("final", "talk.deck.json", deckText("my-talk", "Talk").dropLast(20))

        assertEquals(listOf(copy), otherCopiesOf(damaged).map { it.file })
    }

    @Test
    fun theIdComesFromTheRootObjectOnly() {
        assertEquals("deck", topLevelId("""{"slides":[{"id":"s1"}],"title":"\"id\": {","id":"deck"}"""))
        assertEquals("a\"b", topLevelId("""{"id":"a\"b","title":"cut"""))
        assertNull(topLevelId("""{"slides":[{"id":"s1"}],"title":"id"}"""))
        assertNull(topLevelId("""{"id":"cut off"""))
        assertNull(topLevelId("""{"id":7,"title":"id"}"""))
        assertNull(topLevelId("damaged"))
    }

    @Test
    fun onlyTheStartOfABigFileIsRead() {
        val id = "\"id\":\"deck\""
        fun fileWith(json: String) = Files.writeString(root.resolve("big.deck.json"), json)
        assertEquals("deck", readDeckId(fileWith("""{"title":"${"é".repeat(5_000)}",$id}""")))
        assertNull(readDeckId(fileWith("""{"title":"${"x".repeat(70_000)}",$id}""")))
    }
}
