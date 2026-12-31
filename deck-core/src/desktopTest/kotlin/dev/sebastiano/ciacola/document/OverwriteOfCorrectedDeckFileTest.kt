package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The author overwrites a damaged deck file, but another app corrected the file and Studio has not looked again yet. */
@OptIn(ExperimentalPathApi::class)
class OverwriteOfCorrectedDeckFileTest {
    private lateinit var root: Path
    private lateinit var target: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-corrected-overwrite")
        target = root.resolve("talk.deck.json")
        Files.writeString(target, deckText("Base"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun makeDoc(title: String) =
        DeckDocument(id = "sync-test", title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))))

    private fun deckText(title: String): String = CanonicalJson.print(makeDoc(title))

    /** Opens the deck, edits it when [edited], and lets Studio see a damaged file. */
    private fun withDamagedFile(edited: Boolean, block: suspend (DeckFileSync) -> Unit) = runBlocking {
        val sync = DeckFileSync(target, root.resolve("recovery"), store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            if (edited) assertTrue(store.edit { makeDoc("Mine") })
            Files.writeString(target, "{ damaged")
            assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())
            block(sync)
        } finally {
            sync.close()
        }
    }

    @Test
    fun aCorrectedFileIsLoadedAndNotOverwritten() = withDamagedFile(edited = false) { sync ->
        Files.writeString(target, deckText("Corrected"))
        assertTrue(sync.overwriteExternalInvalid().isFailure)
        assertEquals(deckText("Corrected"), Files.readString(target))
        assertEquals("Corrected", store.document.title)
        assertEquals(SyncState.Saved, store.sync)
    }

    @Test
    fun aCorrectedFileIsAConflictWithUnsavedEdits() = withDamagedFile(edited = true) { sync ->
        Files.writeString(target, deckText("Corrected"))
        assertTrue(sync.overwriteExternalInvalid().isFailure)
        assertEquals(deckText("Corrected"), Files.readString(target))
        assertEquals("Mine", store.document.title)
        assertIs<SyncState.Conflict>(store.sync)
    }

    @Test
    fun aFileThatIsStillDamagedIsOverwrittenAndKeptAsACopy() = withDamagedFile(edited = true) { sync ->
        val copy = sync.overwriteExternalInvalid().getOrThrow()
        assertEquals("{ damaged", Files.readString(copy))
        assertEquals(deckText("Mine"), Files.readString(target))
        assertEquals(SyncState.Saved, store.sync)
    }
}
