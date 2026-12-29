package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.declaredDeckId
import dev.sebastiano.ciacola.decks.reviewDirFor
import dev.sebastiano.ciacola.review.ReviewQueueFile
import dev.sebastiano.ciacola.welcome.NewDeckChoice
import dev.sebastiano.ciacola.welcome.createNewDeck
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Each deck file has its own review comments, also when a copy of it has the same id. */
@OptIn(ExperimentalPathApi::class)
class DeckReviewFolderTest {
    private val root: Path = Files.createTempDirectory("ciacola-review-folder-")
    private val storage: Path = root.resolve("workspace/storyboard")
    private val talks: Path = Files.createDirectories(root.resolve("talks"))
    private val idFolder: Path = storage.resolve("decks/$ID")
    private val original: Path = deck(talks.resolve("talk.deck.json"))

    @AfterTest
    fun cleanUp() = root.deleteRecursively()

    private fun deck(file: Path, id: String = ID): Path {
        Files.createDirectories(file.parent)
        return Files.writeString(file, """{"format":1,"id":"$id","title":"Talk","slides":[{"id":"s1"}]}""")
    }

    private fun copyOf(file: Path, name: String): Path = Files.copy(file, talks.resolve(name))

    /** The folder that Studio uses for [file]. */
    private fun studio(file: Path?, id: String = ID, listed: ListedDeck? = null): Path =
        reviewDirForDeckFile(storage, id, file, listedDeck = { listed })

    /** The folder that the review commands use for `--deck=<file>`. */
    private fun command(file: Path): Path = reviewDirFor(storage.toString(), file.toString())

    private fun writeComments(folder: Path, vararg madeOn: Path?): String {
        Files.createDirectories(folder)
        val text = madeOn.withIndex().joinToString(",", "[", "]") { (i, file) ->
            if (file == null) """{"id":"rc-$i"}""" else """{"id":"rc-$i","deckFilePath":"${file.toString().replace("\\", "\\\\")}"}"""
        }
        Files.writeString(folder.resolve(COMMENTS), text)
        return text
    }

    private fun commentsIn(folder: Path): String = Files.readString(folder.resolve(COMMENTS))

    @Test
    fun `a copy starts without comments and the original keeps its own`() {
        val folder = command(original)
        val comments = writeComments(folder, original)
        val copy = copyOf(original, "talk copy.deck.json")

        val copyFolder = command(copy)
        assertNotEquals(folder, copyFolder)
        assertFalse(Files.exists(copyFolder.resolve(COMMENTS)))
        assertEquals(folder, command(original))
        assertEquals(comments, commentsIn(folder))
    }

    @Test
    fun `comments from an older release stay with their deck`() {
        val comments = writeComments(idFolder, original)

        assertEquals(idFolder, studio(original))
        assertEquals(comments, commentsIn(idFolder))
    }

    @Test
    fun `a copy that is opened first does not take the comments of an older release`() {
        val comments = writeComments(idFolder, original)
        val copy = copyOf(original, "talk copy.deck.json")

        assertNotEquals(idFolder, studio(copy))
        assertEquals(idFolder, studio(original))
        assertEquals(comments, commentsIn(idFolder))
    }

    @Test
    fun `old comments that name no file go to the deck in the catalog`() {
        writeComments(idFolder, null)
        val copy = copyOf(original, "talk copy.deck.json")
        val listed = ListedDeck(listOf(original), isBuiltIn = false)

        assertNotEquals(idFolder, studio(copy, listed = listed))
        assertEquals(idFolder, studio(original, listed = listed))
    }

    @Test
    fun `old comments whose deck was moved before the update go to the file that opens`() {
        writeComments(idFolder, talks.resolve("gone.deck.json"))
        assertEquals(idFolder, studio(original))
    }

    @Test
    fun `a renamed deck keeps its comments`() {
        writeComments(studio(original), original)
        val renamed = Files.move(original, talks.resolve("keynote.deck.json"))

        assertEquals(idFolder, studio(renamed))
        assertEquals(idFolder, command(renamed))
    }

    @Test
    fun `a renamed document keeps its comments when a new document takes its old name`() {
        fun newDocument() = createNewDeck(
            NewDeckChoice(talks, "Keynote"),
            dataDir = root.resolve("data"),
            recoveryRootDir = root.resolve("recovery"),
        )
        val first = newDocument()
        val id = assertNotNull(declaredDeckId(first))
        val folder = studio(first, id)
        val comments = writeComments(folder, first)
        val renamed = Files.move(first, talks.resolve("Keynote final.ciacola"))
        val second = newDocument()
        assertEquals(first, second)
        val secondId = assertNotNull(declaredDeckId(second))
        assertNotEquals(id, secondId)

        assertEquals(folder, studio(renamed, id))
        assertEquals(folder, command(renamed))
        assertEquals(comments, commentsIn(folder))
        assertNotEquals(folder, studio(second, secondId))
    }

    @Test
    fun `a new deck at the path of a deleted deck gets no old comments`() {
        val folder = studio(original)
        val comments = writeComments(folder, original)
        Files.delete(original)
        deck(original, "other")

        assertNotEquals(folder, studio(original, "other"))
        assertNotEquals(folder, command(original))
        assertEquals(comments, commentsIn(folder))
    }

    @Test
    fun `a copy does not take the comments when the original got a new id while no Studio had it open`() {
        // Without a file number, nothing shows that this still is the same file.
        if (runCatching { Files.getAttribute(original, "unix:ino") }.isFailure) return
        val folder = studio(original)
        val comments = writeComments(folder, original)
        val copy = copyOf(original, "talk copy.deck.json")
        deck(original, "other")

        assertNotEquals(folder, studio(copy))
        assertEquals(comments, commentsIn(folder))
    }

    @Test
    fun `a renamed copy keeps its own comments`() {
        val copy = copyOf(original, "talk copy.deck.json")
        studio(original)
        val copyFolder = studio(copy)
        val renamed = Files.move(copy, talks.resolve("short talk.deck.json"))

        assertEquals(copyFolder, studio(renamed))
        assertEquals(idFolder, studio(original))
    }

    @Test
    fun `decks that move together keep their own comments, also when each file was replaced by a save`() {
        val copy = copyOf(original, "talk copy.deck.json")
        val folders = listOf(studio(original), studio(copy))
        val moved = root.resolve("moved")
        // New files with the old names: only the name says which is which.
        val movedOriginal = deck(moved.resolve("talk.deck.json"))
        val movedCopy = deck(moved.resolve("talk copy.deck.json"))
        talks.deleteRecursively()

        assertEquals(folders[1], studio(movedCopy))
        assertEquals(folders[0], studio(movedOriginal))
    }

    @Test
    fun `a new copy at the old place of a renamed copy starts without comments`() {
        val copy = copyOf(original, "talk copy.deck.json")
        studio(original)
        val copyFolder = studio(copy)
        val renamed = Files.move(copy, talks.resolve("short talk.deck.json"))
        assertEquals(copyFolder, studio(renamed))

        val second = studio(copyOf(original, "talk copy.deck.json"))
        assertFalse(second in listOf(idFolder, copyFolder), "$second")
    }

    @Test
    fun `Studio and the review commands use the same folder, whichever comes first`() {
        val copy = copyOf(original, "talk copy.deck.json")
        val studioFolders = listOf(original, copy).map { studio(it) }
        assertEquals(studioFolders, listOf(original, copy).map(::command))

        val waited = reviewDirFor(storage.toString(), deck(talks.resolve("a.deck.json"), "other").toString(), createFolder = true)
        assertEquals(waited, studio(talks.resolve("a.deck.json"), "other"))
    }

    @Test
    fun `a command that only reads leaves no folder behind`() {
        command(original)
        assertFalse(Files.exists(storage))
    }

    @Test
    fun `a link to a deck is the same deck`() {
        val link = runCatching { Files.createSymbolicLink(talks.resolve("link.deck.json"), original) }.getOrNull() ?: return
        assertEquals(studio(original), studio(link))
    }

    @Test
    fun `another letter case is the same deck when the disk says so`() {
        val folder = studio(original)
        val upper = talks.resolve("TALK.deck.json")
        if (Files.exists(upper)) assertEquals(folder, studio(upper))
    }

    @Test
    fun `a built-in deck without a file keeps the folder of its id, and a copy does not take it`() {
        val builtIn = ListedDeck(emptyList(), isBuiltIn = true)
        assertNotEquals(idFolder, studio(original, listed = builtIn))
        assertEquals(idFolder, studio(null, listed = builtIn))
    }

    @Test
    fun `a damaged deck file still owns its comments`() {
        studio(original)
        val copy = copyOf(original, "talk copy.deck.json")
        Files.writeString(original, "{ not json at all")

        assertNotEquals(idFolder, studio(copy))
    }

    @Test
    fun `a deck on a disk that is not connected keeps its comments`() {
        Files.createDirectories(idFolder)
        Files.writeString(
            idFolder.resolve(REVIEW_OWNER_FILE_NAME),
            """{"deckFile":"/Volumes/ciacola-no-such-disk/talk.deck.json"}""",
        )
        assertNotEquals(idFolder, studio(original))
    }

    @Test
    fun `a file that is not there claims nothing`() {
        assertEquals(idFolder, studio(talks.resolve("gone.deck.json")))
        assertFalse(Files.exists(storage))
    }

    @Test
    fun `a workspace that is copied with its comments keeps them in both places`() {
        val inWorkspace = deck(root.resolve("workspace/talks/own.deck.json"), "own")
        val folder = studio(inWorkspace, "own")
        val copiedDeck = deck(root.resolve("second/talks/own.deck.json"), "own")
        val copiedFolder = Files.createDirectories(root.resolve("second/storyboard/decks/own"))
        Files.copy(folder.resolve(REVIEW_OWNER_FILE_NAME), copiedFolder.resolve(REVIEW_OWNER_FILE_NAME))

        assertEquals(copiedFolder, reviewDirForDeckFile(root.resolve("second/storyboard"), "own", copiedDeck) { null })
    }

    @Test
    fun `decks that open at the same time never share a folder`() {
        val files = listOf(original) + (1..7).map { copyOf(original, "talk $it.deck.json") }
        val pool = Executors.newFixedThreadPool(files.size)
        try {
            val folders = pool.invokeAll(files.map { file -> Callable { studio(file) } }).map { it.get() }
            assertEquals(files.size, folders.toSet().size, "$folders")
            assertTrue(idFolder in folders)
            assertEquals(folders, files.map { studio(it) })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `decks that open while another Studio holds the lock do not share a folder`() {
        val copy = copyOf(original, "talk copy.deck.json")
        val (first, second) = whileLocked { studio(original) to studio(copy) }

        assertNotEquals(first, second)
        assertEquals(first, studio(original), "the comments made in the meantime stay with their deck")
        assertEquals(second, studio(copy))
    }

    @Test
    fun `comments still show while another Studio holds the lock`() {
        writeComments(idFolder, original)
        assertEquals(idFolder, whileLocked { studio(original) })

        // A save can replace the file, so the number of the file in the folder is an old one.
        assertEquals(idFolder, studio(original))
        val text = Files.readString(original)
        Files.delete(original)
        Files.writeString(talks.resolve("new"), text)
        Files.move(talks.resolve("new"), original)
        Files.delete(idFolder.resolve(COMMENTS))
        assertEquals(idFolder, whileLocked { studio(original) })
    }

    /** Runs [block] while another thread holds the lock of the review folders. */
    private fun <T> whileLocked(block: () -> T): T {
        val isLocked = CountDownLatch(1)
        val isDone = CountDownLatch(1)
        val holder = thread {
            ReviewQueueFile.withLock(storage.resolve("decks")) {
                isLocked.countDown()
                isDone.await()
            }
        }
        try {
            assertTrue(isLocked.await(30, TimeUnit.SECONDS))
            return block()
        } finally {
            isDone.countDown()
            holder.join()
        }
    }

    private companion object {
        const val ID = "review-folder-talk"
        const val COMMENTS = "review-comments.json"
    }
}
