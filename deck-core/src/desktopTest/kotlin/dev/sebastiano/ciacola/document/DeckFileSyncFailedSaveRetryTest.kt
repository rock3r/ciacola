package dev.sebastiano.ciacola.document

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Studio tries a failed save again by itself. The clock of the sync only moves when a test moves it. */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncFailedSaveRetryTest {
    private lateinit var root: Path
    private lateinit var target: Path

    @Volatile
    private var isRefused = false
    private val store = DeckDocumentStore(
        validator = {
            if (isRefused) listOf(DocumentIssue(IssueSeverity.LoadError, "TEST", "deck", REFUSED_TEXT)) else emptyList()
        },
    )
    private val clock = ManualClock()
    private val ops = FaultyOps()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-failed-save")
        target = root.resolve("talk.deck.json")
        Files.writeString(target, deckText("Base"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private class ManualClock : SyncClock {
        val mono = AtomicLong(0L)
        val reads = AtomicInteger()
        override fun wallTimeMillis(): Long = System.currentTimeMillis()
        override fun monotonicTimeMillis(): Long {
            reads.incrementAndGet()
            return mono.get()
        }
    }

    private class FaultyOps : AtomicFileOps by NativeAtomicFileOps {
        @Volatile
        var failsExchange = false

        @Volatile
        var exchangeError = "No space left on device"

        @Volatile
        var failsMove = false

        @Volatile
        var failsNewFile = false

        /** A folder that cannot be synced once the journal in it is deleted. */
        @Volatile
        var failsSyncWithoutJournalIn: Path? = null

        @Volatile
        var onExchange: () -> Unit = {}
        val exchanges = AtomicInteger()
        val writes = AtomicInteger()

        override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
            onExchange()
            exchanges.incrementAndGet()
            // As in a real error, the path has the id of this save, so no two messages are equal.
            if (failsExchange) throw IOException("$pathA: $exchangeError")
            return NativeAtomicFileOps.exchange(pathA, pathB)
        }

        override fun atomicMove(from: Path, to: Path) {
            if (failsMove) throw IOException("$from -> $to: Input/output error")
            NativeAtomicFileOps.atomicMove(from, to)
        }

        override fun moveToNewFile(from: Path, to: Path) {
            if (failsNewFile) throw IOException("No space left on device")
            NativeAtomicFileOps.moveToNewFile(from, to)
        }

        override fun writeFileAndFsync(path: Path, bytes: ByteArray) {
            writes.incrementAndGet()
            NativeAtomicFileOps.writeFileAndFsync(path, bytes)
        }

        override fun fsyncDirectory(dir: Path) {
            if (dir == failsSyncWithoutJournalIn && Files.notExists(dir.resolve("journal"))) throw IOException("Input/output error")
            NativeAtomicFileOps.fsyncDirectory(dir)
        }
    }

    private fun makeDoc(title: String): DeckDocument = DeckDocument(
        id = "retry-test",
        title = title,
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))),
    )

    private fun deckText(title: String): String = CanonicalJson.print(makeDoc(title))

    private fun replaceTarget(text: String) {
        val tmp = Files.writeString(root.resolve("outside.tmp"), text)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun withOpenDeck(block: suspend CoroutineScope.(DeckFileSync) -> Unit) = runBlocking {
        val sync = DeckFileSync(
            targetFile = target,
            recoveryRootDir = root.resolve("recovery"),
            store = store,
            fileOps = ops,
            clock = clock,
            debounceMs = DEBOUNCE_MS,
            pollIntervalMs = 1L,
        )
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            block(sync)
        } finally {
            sync.close()
        }
    }

    /** Fails to save an edit before the deck file changes, as a full disk does. */
    private suspend fun DeckFileSync.editAndFailToSave(): SyncState.WriteFailed {
        ops.failsExchange = true
        assertTrue(store.edit { makeDoc("Mine") })
        val failed = assertIs<SyncState.WriteFailed>(flushNow())
        assertIs<WriteFailure.BeforeExchange>(failed.failure)
        return failed
    }

    /** Fails to clean up after a save that is already in the deck file. */
    private suspend fun DeckFileSync.editAndFailToCleanUp() {
        ops.failsMove = true
        assertTrue(store.edit { makeDoc("Mine") })
        assertIs<WriteFailure.AfterExchange>(assertIs<SyncState.WriteFailed>(flushNow()).failure)
        assertTrue(Files.exists(journalFile))
    }

    /** Waits until the background loop ran a few more times. A loop reads the clock less than 20 times. */
    private suspend fun awaitPolls() = withTimeout(TIMEOUT_MS) {
        val enough = clock.reads.get() + 60
        while (clock.reads.get() < enough) delay(1L)
    }

    private suspend fun awaitSaved() = withTimeout(TIMEOUT_MS) {
        while (store.sync != SyncState.Saved) delay(1L)
    }

    /** Waits for a state that needs the clock to move on. */
    private suspend fun advanceUntil(matches: () -> Boolean) = withTimeout(TIMEOUT_MS) {
        while (!matches()) {
            clock.mono.addAndGet(500L)
            delay(2L)
        }
    }

    private suspend fun advance(ms: Long) {
        clock.mono.addAndGet(ms)
        awaitPolls()
    }

    @Test
    fun aFailedSaveIsWrittenByItselfAfterTheIntervalAndNotBefore() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        sync.startBackgroundSync(this)

        advance(FAILED_WRITE_RETRY_MS - 1L)
        assertEquals(1, ops.exchanges.get(), "no attempt before the interval ends")
        assertEquals(deckText("Base"), Files.readString(target))

        clock.mono.addAndGet(1L)
        awaitSaved()
        assertEquals(deckText("Mine"), Files.readString(target))
        assertFalse(store.isDirty)
    }

    @Test
    fun aNewEditAfterAFailureIsSavedSoonWithTheOldOne() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        sync.startBackgroundSync(this)
        assertTrue(store.edit { it.copy(slides = it.slides + SlideSpec(id = "s1", beats = listOf(BeatSpec()))) })

        awaitPolls()
        assertEquals(1, ops.exchanges.get(), "the edit can still go on")

        clock.mono.addAndGet(DEBOUNCE_MS)
        awaitSaved()
        val saved = Files.readString(target)
        assertEquals(CanonicalJson.print(store.document), saved)
        assertTrue("Mine" in saved && "s1" in saved, saved)
    }

    @Test
    fun anOutsideChangeDuringTheFailureBecomesAConflict() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        replaceTarget(deckText("Outside"))
        sync.startBackgroundSync(this)

        advance(FAILED_WRITE_RETRY_MS)
        assertEquals(ConflictKind.Unwritten, assertIs<SyncState.Conflict>(store.sync).info.kind)
        repeat(3) { advance(FAILED_WRITE_RETRY_MS) }
        assertIs<SyncState.Conflict>(store.sync)
        assertEquals(deckText("Outside"), Files.readString(target))
        assertEquals("Mine", store.document.title)
    }

    @Test
    fun aFileThatGoesAwayDuringTheFailureIsReportedAndNotCreated() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        val moved = Files.move(target, root.resolve("moved.deck.json"))
        sync.startBackgroundSync(this)

        advanceUntil { (store.sync as? SyncState.WriteFailed)?.failure is WriteFailure.FileMissing }
        // Guards the opposite case: a missing file is never tried again.
        repeat(3) { advance(FAILED_WRITE_RETRY_MS) }
        assertFalse(Files.exists(target))

        Files.move(moved, target)
        advanceUntil { store.sync == SyncState.Saved }
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aNewFileThatCouldNotBeMadeIsTheChoiceOfTheAuthorAgain() = withOpenDeck { sync ->
        Files.delete(target)
        assertTrue(store.edit { makeDoc("Mine") })
        assertIs<WriteFailure.FileMissing>(assertIs<SyncState.WriteFailed>(sync.flushNow()).failure)
        ops.failsNewFile = true
        assertIs<WriteFailure.BeforeExchange>(assertIs<SyncState.WriteFailed>(sync.retryUnresolvedTransaction()).failure)

        ops.failsNewFile = false
        sync.startBackgroundSync(this)
        awaitPolls()
        clock.mono.addAndGet(MissingDeckFile.MISSING_GRACE_MS)
        awaitPolls()
        val failure = assertIs<SyncState.WriteFailed>(store.sync).failure
        assertIs<WriteFailure.FileMissing>(failure, "the banner offers a new file again, without a wait of 30 seconds")
        advance(FAILED_WRITE_RETRY_MS)
        assertFalse(Files.exists(target))

        assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun anInterruptedSaveIsFinishedByItselfWithTheEditsMadeSince() = withOpenDeck { sync ->
        sync.editAndFailToCleanUp()
        assertTrue(store.edit { makeDoc("Later") })
        ops.failsMove = false
        sync.startBackgroundSync(this)

        clock.mono.addAndGet(FAILED_WRITE_RETRY_MS)
        awaitSaved()
        assertFalse(Files.exists(sync.journalFile))
        assertEquals(deckText("Later"), Files.readString(target))
        assertFalse(store.isDirty)
    }

    @Test
    fun anInterruptedSaveOfAMissingFileWaitsForThatFile() = withOpenDeck { sync ->
        sync.editAndFailToCleanUp()
        ops.failsMove = false
        val displacedAt = assertIs<WriteFailure.AfterExchange>(assertIs<SyncState.WriteFailed>(store.sync).failure).displacedAt
        val moved = Files.move(target, root.resolve("moved.deck.json"))
        sync.startBackgroundSync(this)

        repeat(3) { advance(FAILED_WRITE_RETRY_MS) }
        val waiting = assertIs<WriteFailure.AfterExchange>(assertIs<SyncState.WriteFailed>(store.sync).failure)
        assertTrue(waiting.isFileMissing, "the author must put the file back")
        assertEquals(displacedAt, waiting.displacedAt, "the previous copy is still needed")
        assertFalse(Files.exists(target))
        assertTrue(Files.exists(sync.journalFile))

        Files.move(moved, target)
        awaitSaved()
        assertFalse(Files.exists(sync.journalFile))
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun anInterruptedSaveIsFinishedAsSoonAsItsFileIsBack() = withOpenDeck { sync ->
        sync.editAndFailToCleanUp()
        ops.failsMove = false
        val moved = Files.move(target, root.resolve("moved.deck.json"))
        sync.flushNow()
        assertTrue(assertIs<WriteFailure.AfterExchange>(assertIs<SyncState.WriteFailed>(store.sync).failure).isFileMissing)

        // The clock stands still, so this does not wait for the interval.
        Files.move(moved, target)
        sync.startBackgroundSync(this)
        awaitSaved()
        assertFalse(Files.exists(sync.journalFile))
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun aSaveThatOnlyLackedTheLastFolderSyncIsNotAnOutsideChange() = withOpenDeck { sync ->
        ops.failsSyncWithoutJournalIn = sync.syncDir
        assertTrue(store.edit { makeDoc("Mine") })
        assertIs<WriteFailure.AfterExchange>(assertIs<SyncState.WriteFailed>(sync.flushNow()).failure)
        assertFalse(Files.exists(sync.journalFile))
        val failed = store.sync
        sync.startBackgroundSync(this)

        advance(FAILED_WRITE_RETRY_MS)
        assertSame(failed, store.sync, "the folder still cannot be synced")

        ops.failsSyncWithoutJournalIn = null
        clock.mono.addAndGet(FAILED_WRITE_RETRY_MS)
        awaitSaved()
        assertFalse(store.isDirty)
        assertEquals(1, ops.exchanges.get(), "the save was in the file already")
    }

    /** The log lines about failed saves of this deck that [block] causes. */
    private fun failedSaveLines(block: () -> Unit): List<String> {
        val deckLog = CiacolaLoggers.Deck as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        deckLog.addAppender(lines)
        try {
            block()
        } finally {
            deckLog.detachAppender(lines)
        }
        return lines.list.toList().map { it.formattedMessage }
            .filter { "ended as WriteFailed" in it && root.fileName.toString() in it }
    }

    @Test
    fun theLogHasTheCauseOfEachDifferentFailureAndNoDeckText() {
        val lines = failedSaveLines {
            withOpenDeck { sync ->
                sync.editAndFailToSave()
                sync.flushNow()
                ops.exchangeError = "Permission denied"
                sync.flushNow()
                sync.flushNow()
                // The message of this failure quotes the deck.
                isRefused = true
                sync.flushNow()
            }
        }
        assertEquals(3, lines.size, lines.toString())
        assertTrue("IOException: No space left on device" in lines[0], lines[0])
        assertTrue("IOException: Permission denied" in lines[1], lines[1])
        assertTrue("Refused to persist" in lines[2], lines[2])
        for (line in lines) assertFalse(REFUSED_TEXT in line || "Mine" in line, line)
    }

    @Test
    fun aSyncFolderThatCannotBeMadeIsInTheLogWithItsCause() {
        val lines = failedSaveLines {
            withOpenDeck { sync ->
                assertTrue(store.edit { makeDoc("Mine") })
                // A file is in the place of the folder.
                assertTrue(sync.syncDir.toFile().deleteRecursively())
                Files.writeString(sync.syncDir, "")
                repeat(2) { assertIs<SyncState.WriteFailed>(sync.flushNow()) }
            }
        }
        assertEquals(1, lines.size, lines.toString())
        assertTrue("Could not create the sync folder; " in lines.single() && "Exception" in lines.single(), lines.single())
    }

    @Test
    fun theSameFailureIsOneStateAndOneLogLine() {
        val failures = failedSaveLines {
            withOpenDeck { sync ->
                val failed = sync.editAndFailToSave()
                val statesDuringRetries = CopyOnWriteArrayList<SyncState>()
                ops.onExchange = { statesDuringRetries += store.sync }
                sync.startBackgroundSync(this)

                repeat(4) { round ->
                    advance(FAILED_WRITE_RETRY_MS)
                    assertEquals(round + 2, ops.exchanges.get(), "one attempt for each interval")
                    assertSame(failed, store.sync)
                }
                assertEquals(4, statesDuringRetries.size)
                statesDuringRetries.forEach { assertSame(failed, it, "the banner stays during a retry") }
            }
        }
        assertEquals(1, failures.size, failures.toString())
    }

    @Test
    fun aRefusedDocumentWritesNothingUntilItIsValidAgain() = withOpenDeck { sync ->
        assertTrue(store.edit { makeDoc("Mine") })
        isRefused = true
        val refused = assertIs<SyncState.WriteFailed>(sync.flushNow())
        val writes = ops.writes.get()
        sync.startBackgroundSync(this)

        repeat(3) { advance(FAILED_WRITE_RETRY_MS) }
        assertSame(refused, store.sync)
        assertEquals(writes, ops.writes.get())

        isRefused = false
        clock.mono.addAndGet(FAILED_WRITE_RETRY_MS)
        awaitSaved()
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun anOpenGestureHoldsTheRetryUntilItEnds() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        val gesture = assertNotNull(store.begin("Drag"))
        gesture.update { makeDoc("Preview") }
        sync.startBackgroundSync(this)

        advance(2 * FAILED_WRITE_RETRY_MS)
        assertEquals(1, ops.exchanges.get())
        assertEquals(deckText("Base"), Files.readString(target))

        gesture.cancel()
        awaitSaved()
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    /** Guards the opposite case: it also passes without the retry. */
    @Test
    fun aReadOnlyDeckIsNeverTriedAgain() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        store.setSyncState(SyncState.ReadOnly("Test"))
        sync.startBackgroundSync(this)

        repeat(3) { advance(FAILED_WRITE_RETRY_MS) }
        assertIs<CloseFlushResult.HeldWriteFailed>(sync.flushOnClose())
        assertEquals(1, ops.exchanges.get())
        assertEquals(deckText("Base"), Files.readString(target))
    }

    @Test
    fun aFailedOverwriteOfADamagedFileIsFinishedWithoutUnsavedEdits() = withOpenDeck { sync ->
        replaceTarget("{ damaged")
        assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())
        ops.failsExchange = true
        assertTrue(sync.overwriteExternalInvalid().isSuccess)
        assertIs<SyncState.WriteFailed>(store.sync)
        assertFalse(store.isDirty)
        ops.failsExchange = false
        sync.startBackgroundSync(this)

        clock.mono.addAndGet(FAILED_WRITE_RETRY_MS)
        awaitSaved()
        assertEquals(deckText("Base"), Files.readString(target))
    }

    @Test
    fun closeTriesAFailedSaveOnceMore() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        assertIs<CloseFlushResult.HeldWriteFailed>(sync.flushOnClose())
        assertEquals(2, ops.exchanges.get(), "one more attempt")

        ops.failsExchange = false
        assertEquals(CloseFlushResult.Clean, sync.flushOnClose())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    @Test
    fun closeFinishesAnInterruptedSave() = withOpenDeck { sync ->
        sync.editAndFailToCleanUp()
        ops.failsMove = false
        assertEquals(CloseFlushResult.Clean, sync.flushOnClose())
        assertFalse(Files.exists(sync.journalFile))
        assertEquals(1, ops.exchanges.get(), "the edit was in the file already")
    }

    /** Guards the opposite case: only the author creates the file again. */
    @Test
    fun closeIsHeldForAMissingFile() = withOpenDeck { sync ->
        Files.delete(target)
        assertTrue(store.edit { makeDoc("Mine") })
        repeat(2) {
            assertIs<WriteFailure.FileMissing>(assertIs<CloseFlushResult.HeldWriteFailed>(sync.flushOnClose()).failure)
        }
        assertFalse(Files.exists(target))
    }

    @Test
    fun flushNowTriesAFailedSaveOnceMore() = withOpenDeck { sync ->
        sync.editAndFailToSave()
        ops.failsExchange = false
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(deckText("Mine"), Files.readString(target))
    }

    private companion object {
        const val DEBOUNCE_MS = 350L
        const val REFUSED_TEXT = "Refused by the test"
        const val TIMEOUT_MS = 10_000L
    }
}
