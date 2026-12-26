package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.ConflictKind
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Opening a recovery copy over the open deck leaves a save state that is true. */
class StudioRecoveryCopySyncStateTest {
    private val dir: Path = createTempDirectory("ciacola-recovery-copy-state")
    private val file: Path = dir.resolve("talk.deck.json")
    private val store = DeckDocumentStore()
    private val sync = DeckFileSync(file, dir.resolve("recovery"), store)

    @BeforeTest
    fun setUp() {
        Files.writeString(file, deckText("Open"))
    }

    @AfterTest
    fun tearDown() {
        sync.close()
        dir.toFile().deleteRecursively()
    }

    private fun deckText(title: String): String =
        CanonicalJson.print(DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1"))))

    private fun copyOf(title: String): Path =
        dir.resolve("$title-copy.deck.json").also { Files.writeString(it, deckText(title)) }

    private fun openCopy(title: String) {
        assertTrue(openRecoveryCopyIntoStore(copyOf(title), DeckEntry(id = "talk", title = "Talk"), store))
        assertEquals(title, store.document.title)
    }

    @Test
    fun aCopyEqualToTheSavedDeckLeavesNothingToSave() = runBlocking {
        assertEquals(DeckLoadState.Loaded, sync.open())

        openCopy("Open")

        assertEquals(StudioSaveState.Saved, studioSaveStateFor(store))
    }

    @Test
    fun aDifferentCopyIsSavedToTheDeckFile() = runBlocking {
        assertEquals(DeckLoadState.Loaded, sync.open())

        openCopy("Copy")

        assertEquals(StudioSaveState.Saving, studioSaveStateFor(store))
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Copy"), Files.readString(file))
    }

    @Test
    fun aDamagedDeckFileIsStillReportedAsDamaged() = runBlocking {
        assertEquals(DeckLoadState.Loaded, sync.open())
        Files.writeString(file, "{ damaged")
        assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())

        openCopy("Copy")

        assertIs<SyncState.ExternalInvalid>(sync.flushNow())
        assertEquals("{ damaged", Files.readString(file))
        assertTrue(sync.overwriteExternalInvalid().isSuccess)
        assertEquals(SyncState.Saved, store.sync)
        assertEquals(deckText("Copy"), Files.readString(file))
    }

    @Test
    fun aSecondCopyCanReplaceTheOneOpenedInPlaceOfADamagedFile() = runBlocking {
        Files.writeString(file, "{ damaged")
        assertIs<DeckLoadState.Invalid>(sync.open())
        assertTrue(sync.openRecoveryCopy(copyOf("First")))

        openCopy("Second")

        assertIs<SyncState.ExternalInvalid>(sync.flushNow())
        assertTrue(sync.overwriteExternalInvalid().isSuccess)
        assertEquals(deckText("Second"), Files.readString(file))
    }

    @Test
    fun anUnsettledOutsideChangeStaysAConflict() = runBlocking {
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertTrue(store.edit("Rename") { it.copy(title = "Mine") })
        Files.writeString(file, deckText("Outside"))
        assertIs<SyncState.Conflict>(sync.pollExternalChangesNow())

        openCopy("Copy")

        assertEquals(ConflictKind.Unwritten, assertIs<SyncState.Conflict>(store.sync).info.kind)
        assertEquals(SyncState.Saved, sync.keepMine())
        assertEquals(deckText("Copy"), Files.readString(file))
    }

    @Test
    fun aCopyInAReadOnlyDeckLeavesNothingToSaveAndLaterChangesLoad() = runBlocking {
        DeckFileSync(file, dir.resolve("recovery"), DeckDocumentStore()).use { otherStudio ->
            otherStudio.open()
            sync.open()
            assertTrue(store.isReadOnly)

            openCopy("Copy")

            assertFalse(store.isDirty)
            assertFalse(store.canUndo)
            assertEquals(CloseFlushResult.Clean, sync.flushOnClose())

            Files.writeString(file, deckText("Changed later"))
            sync.pollExternalChangesNow()
            assertEquals("Changed later", store.document.title)
        }
    }
}
