package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** Two decks with the same file name in different folders keep their recovery copies apart. */
@OptIn(ExperimentalPathApi::class)
class RecoveryCopiesOfSameNameTest {
    private lateinit var root: Path
    private lateinit var recovery: Path

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("recovery-same-name")
        recovery = root.resolve("recovery")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "same-name", title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))))

    private fun syncOf(folder: String, title: String): DeckFileSync {
        val file = Files.createDirectories(root.resolve(folder)).resolve("talk.deck.json")
        Files.writeString(file, CanonicalJson.print(deck(title)))
        return DeckFileSync(file, recovery, DeckDocumentStore())
    }

    @Test
    fun eachDeckListsOnlyItsOwnCopies() = runBlocking {
        val first = syncOf("first", "First")
        val second = syncOf("second", "Second")
        try {
            first.open()
            second.open()
            val firstCopy = first.saveRecoveryCopy().getOrThrow()
            val secondCopy = second.saveRecoveryCopy().getOrThrow()

            assertEquals(listOf(firstCopy), first.listRecoveryCopies())
            assertEquals(listOf(secondCopy), second.listRecoveryCopies())
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun theSameDeckFindsItsCopiesTheNextTimeItOpens() = runBlocking {
        val before = syncOf("first", "First")
        val copy = try {
            before.open()
            before.saveRecoveryCopy().getOrThrow()
        } finally {
            before.close()
        }
        // The same file, with a longer way to write its path.
        val after = DeckFileSync(root.resolve("second/../first/talk.deck.json"), recovery, DeckDocumentStore())
        after.use { assertEquals(listOf(copy), it.listRecoveryCopies()) }
    }

    @Test
    fun copiesInTheFolderOfOlderVersionsStayListed() = runBlocking {
        val old = Files.createDirectories(recovery.resolve("talk")).resolve("1-manual.deck.json")
        Files.writeString(old, CanonicalJson.print(deck("Old")))
        val sync = syncOf("first", "First")
        try {
            sync.open()
            val copy = sync.saveRecoveryCopy().getOrThrow()
            assertEquals(setOf(copy, old), sync.listRecoveryCopies().toSet())
            assertEquals(listOf(old), Files.list(old.parent).use { it.toList() }, "nothing new goes to the old folder")
        } finally {
            sync.close()
        }
    }
}
