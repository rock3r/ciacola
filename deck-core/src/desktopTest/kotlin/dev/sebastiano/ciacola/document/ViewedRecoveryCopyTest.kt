package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A recovery copy in a read-only deck is for viewing only: no edit, no undo, and the file always comes back. */
@OptIn(ExperimentalPathApi::class)
class ViewedRecoveryCopyTest {
    private lateinit var root: Path
    private lateinit var target: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("viewed-recovery-copy")
        target = root.resolve("talk.deck.json")
        replaceTarget(text("Base"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))))

    private fun text(title: String) = CanonicalJson.print(deck(title))

    private fun replaceTarget(text: String) {
        val tmp = Files.writeString(root.resolve("outside.tmp"), text)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun newSync(store: DeckDocumentStore = this.store) = DeckFileSync(target, root.resolve("recovery"), store)

    private fun view(title: String) {
        assertTrue(store.viewRecoveryCopy(deck(title), "$title.deck.json", emptyList()))
        assertEquals(title, store.document.title)
    }

    /** Another Studio holds the lock of the deck, so this one opens it read-only. */
    private fun whileLocked(block: suspend (DeckFileSync) -> Unit) = runBlocking {
        newSync(DeckDocumentStore()).use { other ->
            other.open()
            newSync().use { block(it) }
        }
    }

    @Test
    fun aCopyIsNoEditAndTheDeckComesBack() = whileLocked { sync ->
        sync.open()
        assertTrue(store.isReadOnly)

        view("First")
        view("Second")
        assertEquals("Second.deck.json", store.viewedCopy?.fileName)
        assertFalse(store.isDirty)
        assertFalse(store.canUndo)
        assertEquals(CloseFlushResult.Clean, sync.flushOnClose())

        store.endCopyView()
        assertEquals("Base", store.document.title)
        assertNull(store.viewedCopy)
        assertFalse(store.isDirty)
        assertTrue(store.isReadOnly)
        assertEquals(text("Base"), Files.readString(target))
    }

    @Test
    fun aLaterVersionOfTheFileReplacesTheCopy() = whileLocked { sync ->
        sync.open()
        view("Copy")

        replaceTarget(text("Later"))
        sync.pollExternalChangesNow()

        assertEquals("Later", store.document.title)
        assertNull(store.viewedCopy)
        assertFalse(store.isDirty)
        assertFalse(store.canUndo, "undo does nothing in a read-only deck")
    }

    @Test
    fun theCopyNeverGoesIntoAFileThatIsWritableAgain() = runBlocking {
        newSync().use { sync ->
            sync.open()
            replaceTarget("""{"format": 99, "id": "talk"}""")
            assertIs<SyncState.ReadOnly>(sync.pollExternalChangesNow())
            view("Copy")

            replaceTarget(text("Base"))
            assertEquals(SyncState.Saved, sync.pollExternalChangesNow())

            assertEquals("Base", store.document.title)
            assertTrue(store.edit { it.copy(title = "Mine") })
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(text("Mine"), Files.readString(target))
        }
    }

    @Test
    fun aCopyOverAnUnusableFileGoesBackToItsProblem() = whileLocked { sync ->
        val copy = Files.writeString(root.resolve("copy.deck.json"), text("Copy"))
        replaceTarget("{ damaged")
        assertIs<DeckLoadState.Invalid>(sync.open())

        assertTrue(sync.openRecoveryCopy(copy))
        assertEquals("copy.deck.json", store.viewedCopy?.fileName)
        assertEquals("Copy", store.document.title)

        store.endCopyView()
        assertIs<DeckLoadState.Invalid>(store.load)
        assertEquals("{ damaged", Files.readString(target))
    }

    @Test
    fun aCopyOverAFileInANewerFormatGoesBackToItsProblem() = runBlocking<Unit> {
        val copy = Files.writeString(root.resolve("copy.deck.json"), text("Copy"))
        replaceTarget("""{"format": 99, "id": "talk"}""")
        newSync().use { sync ->
            assertIs<DeckLoadState.ReadOnlyNewerFormat>(sync.open())
            assertTrue(sync.openRecoveryCopy(copy))
            assertEquals(DeckLoadState.Loaded, store.load)

            store.endCopyView()
            assertIs<DeckLoadState.ReadOnlyNewerFormat>(store.load)
        }
    }

    @Test
    fun aCopyIsNotForViewingInAWritableDeckOrOverEdits() {
        store.loadInitial(deck("Base"), readOnlyReason = null)
        assertFalse(store.viewRecoveryCopy(deck("Copy"), "copy.deck.json", emptyList()))

        store.edit { it.copy(title = "Mine") }
        store.setSyncState(SyncState.ReadOnly("newer format"))
        assertFalse(store.viewRecoveryCopy(deck("Copy"), "copy.deck.json", emptyList()))
        assertEquals("Mine", store.document.title)
    }
}
