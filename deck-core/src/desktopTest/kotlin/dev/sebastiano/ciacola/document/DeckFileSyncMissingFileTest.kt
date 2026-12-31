package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue

/** The deck file is renamed, moved or deleted while the deck is open. */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncMissingFileTest {
    private lateinit var root: Path
    private lateinit var folder: Path
    private lateinit var target: Path
    private val store = DeckDocumentStore()
    private val clock = ManualClock()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-missing-file")
        folder = Files.createDirectory(root.resolve("talks"))
        target = folder.resolve("talk.deck.json")
        Files.writeString(target, deckText("Base"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private class ManualClock : SyncClock {
        val mono = AtomicLong(0L)
        override fun wallTimeMillis(): Long = System.currentTimeMillis()
        override fun monotonicTimeMillis(): Long = mono.get()
    }

    private fun makeDoc(title: String): DeckDocument = DeckDocument(
        id = "missing-test",
        title = title,
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))),
    )

    private fun deckText(title: String): String = CanonicalJson.print(makeDoc(title))

    private val syncDir: Path get() = folder.resolve(".talk.deck.json.sync")

    /**
     * Windows does not rename a folder that has an open file in it, and Studio keeps its lock file open. So nobody can
     * put another folder at the path of an open deck there, and the rest of such a test does not apply.
     */
    private fun moveFolder(from: Path, to: Path): Path = try {
        Files.move(from, to)
    } catch (e: FileSystemException) {
        assumeTrue("Windows does not move the folder of an open deck", !System.getProperty("os.name").startsWith("Windows"))
        throw e
    }

    private fun temporaryFiles(): List<Path> =
        Files.list(syncDir).use { files -> files.filter { it.fileName.toString().endsWith(".tmp") }.toList() }

    private fun withOpenDeck(
        fileOps: AtomicFileOps = NativeAtomicFileOps,
        stepHook: suspend (SyncStep) -> Unit = {},
        block: suspend CoroutineScope.(DeckFileSync) -> Unit,
    ) = runBlocking {
        val sync = DeckFileSync(
            targetFile = target,
            recoveryRootDir = root.resolve("recovery"),
            store = store,
            fileOps = fileOps,
            clock = clock,
            debounceMs = 0L,
            pollIntervalMs = 5L,
            stepHook = stepHook,
        )
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            block(sync)
        } finally {
            sync.close()
        }
    }

    private suspend fun DeckFileSync.editAndFailToSave() {
        assertTrue(store.edit { makeDoc("Mine") })
        assertIs<SyncState.WriteFailed>(flushNow())
    }

    private suspend fun awaitSync(what: String, matches: (SyncState) -> Boolean) = withTimeout(10_000L) {
        while (!matches(store.sync)) delay(5L)
        assertTrue(matches(store.sync), what)
    }

    @Test
    fun retryAfterARenameSavesANewFileAndLaterEditsSaveNormally() = withOpenDeck { sync ->
        val renamed = folder.resolve("renamed.deck.json")
        Files.move(target, renamed)
        sync.editAndFailToSave()
        assertFalse(Files.exists(target), "a save must not create the file again")

        assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
        assertEquals(deckText("Mine"), Files.readString(target))
        assertEquals(deckText("Base"), Files.readString(renamed), "the renamed file stays as it was")
        assertEquals(emptyList(), temporaryFiles())

        assertEquals(SyncState.Saved, sync.pollExternalChangesNow())
        assertEquals(0L, sync.externalReloadCount, "the new file is not an outside change")

        assertTrue(store.edit { makeDoc("Later") })
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Later"), Files.readString(target))
        store.undo()
        assertEquals("Mine", store.document.title)
    }

    @Test
    fun retryAfterADeleteKeepsEveryEditMadeSince() = withOpenDeck { sync ->
        Files.delete(target)
        sync.editAndFailToSave()
        assertTrue(store.edit { makeDoc("Mine again") })

        assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
        assertEquals(deckText("Mine again"), Files.readString(target))
        assertEquals(CloseFlushResult.Clean, sync.flushOnClose())
    }

    @Test
    fun onlyRetryCreatesTheFileAgain() = withOpenDeck { sync ->
        Files.delete(target)
        sync.editAndFailToSave()

        sync.flushNow()
        sync.pollExternalChangesNow()
        assertIs<CloseFlushResult.HeldWriteFailed>(sync.flushOnClose())
        sync.startBackgroundSync(this)
        repeat(20) {
            clock.mono.addAndGet(1_000L)
            store.edit { makeDoc("Mine $it") }
            delay(10L)
        }
        assertIs<SyncState.WriteFailed>(store.sync)
        assertFalse(Files.exists(target))
    }

    @Test
    fun retryDoesNotCreateAFolderThatIsGoneAndWorksWhenItIsBack() = withOpenDeck { sync ->
        moveFolder(folder, root.resolve("moved"))
        sync.editAndFailToSave()

        val failed = assertIs<SyncState.WriteFailed>(sync.retryUnresolvedTransaction())
        assertEquals("The folder of the deck file was moved or deleted.", failed.failure.message)
        assertFalse(Files.exists(folder))

        Files.createDirectory(folder)
        assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
        assertEquals(deckText("Mine"), Files.readString(target))

        assertTrue(store.edit { makeDoc("Later") })
        assertEquals(SyncState.Saved, sync.flushNow(), "the sync folder is there again too")
        assertEquals(deckText("Later"), Files.readString(target))
    }

    private fun folderIsMissing(): Boolean =
        assertIs<WriteFailure.FileMissing>(assertIs<SyncState.WriteFailed>(store.sync).failure).folderMissing

    @Test
    fun theReportSaysWhetherTheFolderIsThereNow() = withOpenDeck { sync ->
        Files.delete(target)
        sync.editAndFailToSave()
        assertFalse(folderIsMissing())

        moveFolder(folder, root.resolve("moved"))
        sync.pollExternalChangesNow()
        assertTrue(folderIsMissing(), "a new file cannot be made")

        Files.createDirectory(folder)
        sync.pollExternalChangesNow()
        assertFalse(folderIsMissing(), "a new file can be made again")
        assertFalse(Files.exists(target), "but only the author makes it")
    }

    private class KeepsJournal : AtomicFileOps by NativeAtomicFileOps {
        var failing = true
        override fun deleteIfExists(path: Path) {
            if (failing && path.fileName.toString() == "journal") throw IOException("Input/output error")
            NativeAtomicFileOps.deleteIfExists(path)
        }
    }

    @Test
    fun aFolderThatComesBackWithAnUnfinishedSaveIsFinished() {
        val ops = KeepsJournal()
        withOpenDeck(fileOps = ops) { sync ->
            sync.editAndFailToSave()
            val moved = moveFolder(folder, root.resolve("moved"))
            sync.flushNow()
            assertTrue(folderIsMissing())
            ops.failing = false

            moveFolder(moved, folder)
            assertEquals(SyncState.Saved, sync.pollExternalChangesNow())
            assertFalse(Files.exists(sync.journalFile))
            assertEquals(deckText("Mine"), Files.readString(target))
        }
    }

    @Test
    fun aFolderThatComesBackWithAnUnfinishedSaveButNoDeckFileWaitsForTheFile() {
        val ops = KeepsJournal()
        withOpenDeck(fileOps = ops) { sync ->
            sync.editAndFailToSave()
            val moved = moveFolder(folder, root.resolve("moved"))
            sync.flushNow()
            assertTrue(folderIsMissing())
            ops.failing = false
            val deckFile = Files.move(moved.resolve(target.fileName), root.resolve("elsewhere.deck.json"))

            moveFolder(moved, folder)
            val waiting = assertIs<SyncState.WriteFailed>(sync.pollExternalChangesNow()).failure
            assertTrue(assertIs<WriteFailure.AfterExchange>(waiting).isFileMissing)
            sync.retryUnresolvedTransaction()
            assertFalse(Files.exists(target), "only the old file can finish that save")

            Files.move(deckFile, target)
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(deckText("Mine"), Files.readString(target))
        }
    }

    @Test
    fun aFileThatComesBackUnchangedIsSavedAgain() = withOpenDeck { sync ->
        val renamed = folder.resolve("renamed.deck.json")
        Files.move(target, renamed)
        sync.editAndFailToSave()

        Files.move(renamed, target)
        assertEquals(SyncState.Dirty, sync.pollExternalChangesNow())
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aFileThatComesBackWithoutItsSyncFolderIsSavedAgain() = withOpenDeck { sync ->
        moveFolder(folder, root.resolve("moved"))
        sync.editAndFailToSave()

        Files.createDirectory(folder)
        Files.writeString(target, deckText("Base"))
        assertEquals(SyncState.Dirty, sync.pollExternalChangesNow())
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    /** Puts a new folder with the deck at the path of the old one, and opens it as another Studio does. */
    private suspend fun openInANewFolderAsAnotherStudio(): Pair<DeckFileSync, DeckDocumentStore> {
        Files.createDirectory(folder)
        Files.writeString(target, deckText("Base"))
        val otherStore = DeckDocumentStore()
        val other = DeckFileSync(targetFile = target, recoveryRootDir = root.resolve("other-recovery"), store = otherStore, debounceMs = 0L)
        assertEquals(DeckLoadState.Loaded, other.open())
        assertFalse(otherStore.isReadOnly, "the other Studio has the lock")
        return other to otherStore
    }

    private fun assertOtherStudioHasTheDeck(state: SyncState) {
        assertEquals("Another Studio has this deck open.", assertIs<SyncState.WriteFailed>(state).failure.message)
        assertEquals(deckText("Base"), Files.readString(target))
    }

    @Test
    fun aFileThatComesBackInAFolderOfAnotherStudioWaitsForThatStudio() = withOpenDeck { sync ->
        moveFolder(folder, root.resolve("moved"))
        sync.editAndFailToSave()

        val (other, _) = openInANewFolderAsAnotherStudio()
        try {
            assertOtherStudioHasTheDeck(sync.pollExternalChangesNow())
            assertOtherStudioHasTheDeck(sync.retryUnresolvedTransaction())
        } finally {
            other.close()
        }
        sync.retryUnresolvedTransaction()
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aSaveDoesNotWriteInAFolderOfAnotherStudio() = withOpenDeck { sync ->
        moveFolder(folder, root.resolve("moved"))
        val (other, otherStore) = openInANewFolderAsAnotherStudio()
        try {
            assertTrue(store.edit { makeDoc("Mine") })
            assertOtherStudioHasTheDeck(sync.flushNow())

            assertTrue(otherStore.edit { makeDoc("Theirs") })
            assertEquals(SyncState.Saved, other.flushNow())
            assertEquals(deckText("Theirs"), Files.readString(target))
        } finally {
            other.close()
        }
    }

    @Test
    fun aSaveInANewFolderWithTheSameDeckMakesTheSyncFolderAgain() = withOpenDeck { sync ->
        moveFolder(folder, root.resolve("moved"))
        Files.createDirectory(folder)
        Files.writeString(target, deckText("Base"))
        assertTrue(store.edit { makeDoc("Mine") })
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aSaveMakesTheQuarantineFolderAgainWhenOnlyThatIsGone() = withOpenDeck { sync ->
        Files.delete(sync.quarantineDir)
        assertTrue(store.edit { makeDoc("Mine") })
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aFileThatComesBackWithOtherContentIsAConflict() = withOpenDeck { sync ->
        Files.delete(target)
        sync.editAndFailToSave()

        Files.writeString(target, deckText("Outside"))
        val conflict = assertIs<SyncState.Conflict>(sync.pollExternalChangesNow())
        assertEquals(ConflictKind.Unwritten, conflict.info.kind)
        assertEquals("Mine", store.document.title)
        assertEquals(deckText("Outside"), Files.readString(target))
    }

    @Test
    fun retryDoesNotWriteOverAFileThatCameBackWithOtherContent() = withOpenDeck { sync ->
        Files.delete(target)
        sync.editAndFailToSave()

        Files.writeString(target, deckText("Outside"))
        assertIs<SyncState.Conflict>(sync.retryUnresolvedTransaction())
        assertEquals(deckText("Outside"), Files.readString(target))
    }

    @Test
    fun aFileThatAppearsDuringRetryIsNotLost() {
        var appears: String? = null
        withOpenDeck(
            stepHook = { step ->
                if (step == SyncStep.WriteAfterTmp) appears?.let { Files.writeString(target, it) }
            },
        ) { sync ->
            Files.delete(target)
            sync.editAndFailToSave()

            appears = deckText("Outside")
            assertIs<SyncState.Conflict>(sync.retryUnresolvedTransaction())
            assertEquals(deckText("Outside"), Files.readString(target))
            assertEquals("Mine", store.document.title)
            assertEquals(emptyList(), temporaryFiles())
        }
    }

    @Test
    fun theOldFileThatAppearsDuringRetryGetsTheEdits() {
        var appears: String? = null
        withOpenDeck(
            stepHook = { step ->
                if (step == SyncStep.WriteAfterTmp) appears?.let { Files.writeString(target, it) }
            },
        ) { sync ->
            Files.delete(target)
            sync.editAndFailToSave()

            appears = deckText("Base")
            assertEquals(SyncState.Dirty, sync.retryUnresolvedTransaction())
            appears = null
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(deckText("Mine"), Files.readString(target))
        }
    }

    @Test
    fun aCrashDuringRetryLeavesNoHalfDeckFile() {
        var crashes = false
        withOpenDeck(
            stepHook = { step -> if (crashes && step == SyncStep.WriteAfterTmp) error("Simulated crash") },
        ) { sync ->
            Files.delete(target)
            sync.editAndFailToSave()

            crashes = true
            val crash = runCatching { sync.retryUnresolvedTransaction() }.exceptionOrNull()
            assertEquals("Simulated crash", crash?.message)
            assertFalse(Files.exists(target))
            assertEquals(listOf(deckText("Mine")), temporaryFiles().map { Files.readString(it) })
        }
    }

    @Test
    fun retryLeavesAMissingFileToAnUnfinishedSave() {
        val ops = object : AtomicFileOps by NativeAtomicFileOps {
            var failing = true
            override fun deleteIfExists(path: Path) {
                if (failing && path.fileName.toString() == "journal") throw IOException("Disk error")
                NativeAtomicFileOps.deleteIfExists(path)
            }
        }
        withOpenDeck(fileOps = ops) { sync ->
            sync.editAndFailToSave()
            assertTrue(Files.exists(sync.journalFile))
            val moved = folder.resolve("moved.deck.json")
            Files.move(target, moved)
            ops.failing = false

            assertIs<SyncState.WriteFailed>(sync.retryUnresolvedTransaction())
            assertFalse(Files.exists(target))
            assertTrue(Files.exists(sync.journalFile))

            Files.move(moved, target)
            assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
            assertEquals(deckText("Mine"), Files.readString(target))
        }
    }

    @Test
    fun aProgramThatDeletesAndWritesTheFileCausesNoFalseAlarm() = withOpenDeck { sync ->
        sync.startBackgroundSync(this)
        Files.delete(target)
        assertTrue(store.edit { makeDoc("Mine") })
        // Time stands still for the sync, so many automatic saves fall in the same moment.
        repeat(40) {
            assertFalse(store.sync is SyncState.WriteFailed, "no alarm while the file is gone for a moment")
            delay(5L)
        }

        Files.move(Files.writeString(folder.resolve("outside.tmp"), deckText("Base")), target, StandardCopyOption.ATOMIC_MOVE)
        awaitSync("the edit is saved") { it == SyncState.Saved }
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aFileThatStaysAwayIsReportedAndTheReportEndsWhenItIsBack() = withOpenDeck { sync ->
        sync.startBackgroundSync(this)
        Files.delete(target)
        assertTrue(store.edit { makeDoc("Mine") })
        withTimeout(10_000L) {
            while (store.sync !is SyncState.WriteFailed) {
                clock.mono.addAndGet(500L)
                delay(10L)
            }
        }
        assertEquals("The deck file was moved or deleted.", (store.sync as SyncState.WriteFailed).failure.message)

        Files.move(Files.writeString(folder.resolve("outside.tmp"), deckText("Base")), target, StandardCopyOption.ATOMIC_MOVE)
        awaitSync("the edit is saved") { it == SyncState.Saved }
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun retryCreatesTheFileAfterAnInvalidOneWasDeleted() = withOpenDeck { sync ->
        Files.writeString(target, "{ damaged")
        assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())
        Files.delete(target)
        assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow(), "it can be back in a moment")
        clock.mono.addAndGet(60_000L)
        assertIs<SyncState.WriteFailed>(sync.pollExternalChangesNow())

        assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
        assertEquals(deckText("Base"), Files.readString(target))
    }
}
