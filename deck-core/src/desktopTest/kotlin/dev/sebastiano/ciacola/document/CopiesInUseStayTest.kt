package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The cleanup of old copies never takes a file that the banner above the stage still names. */
@OptIn(ExperimentalPathApi::class)
class CopiesInUseStayTest {
    private lateinit var root: Path
    private lateinit var target: Path
    private val store = DeckDocumentStore()

    private class FakeClock(var nowMs: Long = 1_700_000_000_000L) : SyncClock {
        override fun wallTimeMillis(): Long = nowMs
        override fun monotonicTimeMillis(): Long = nowMs
    }

    private val clock = FakeClock()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("copies-in-use")
        target = root.resolve("talk.deck.json")
        Files.writeString(target, CanonicalJson.print(deck("Base")))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))))

    private suspend fun DeckFileSync.sweepAfterRetention() {
        sweepNow() // The retention time starts when a sweep first sees a file.
        clock.nowMs += DeckFileSync.DEFAULT_RETENTION_MS + 1_000L
        sweepNow()
    }

    /** Studio's save replaced the version of another app, so the banner offers to load that version. */
    private fun withOverwrittenVersion(block: suspend (DeckFileSync, Path) -> Unit) {
        var outsideEdit = true
        val sync = DeckFileSync(
            targetFile = target,
            recoveryRootDir = root.resolve("recovery"),
            store = store,
            clock = clock,
            stepHook = { step ->
                if (step == SyncStep.WriteAfterCheck && outsideEdit) {
                    outsideEdit = false
                    Files.writeString(target, CanonicalJson.print(deck("Outside")))
                }
            },
        )
        sync.use {
            runBlocking {
                it.open()
                store.edit { deck("Mine") }
                it.flushNow()
                val info = assertIs<SyncState.Conflict>(store.sync).info
                assertEquals(ConflictKind.Overwrote, info.kind)
                block(it, Path.of(info.theirsPath))
            }
        }
    }

    @Test
    fun theVersionThatAConflictOffersCannotBeDismissed() = withOverwrittenVersion { sync, theirs ->
        assertFalse(sync.dismissQuarantineEntry(theirs.fileName.toString()))
        sync.sweepAfterRetention()

        assertTrue(Files.exists(theirs))
        assertTrue(sync.takeTheirs().isSuccess)
        assertEquals("Outside", store.document.title)
    }

    @Test
    fun itCanBeDismissedAfterTheAuthorHasChosen() = withOverwrittenVersion { sync, theirs ->
        sync.keepMine()

        assertTrue(sync.dismissQuarantineEntry(theirs.fileName.toString()))
        sync.sweepAfterRetention()
        assertFalse(Files.exists(theirs))
    }

    @Test
    fun thePreviousCopyOfAnUnfinishedSaveStays() {
        DeckFileSync(target, root.resolve("recovery"), store, clock = clock).use { sync ->
            runBlocking {
                sync.open()
                store.edit { deck("Mine") }
                assertEquals(SyncState.Saved, sync.flushNow())
                val previous = sync.listQuarantineEntries(includeDismissed = true).single { it.kind == QuarantineKind.Base }.path
                store.setSyncState(SyncState.WriteFailed(WriteFailure.AfterExchange(previous.toString(), "cleanup failed")))

                sync.sweepAfterRetention()
                assertTrue(Files.exists(previous))

                store.setSyncState(SyncState.Saved)
                sync.sweepAfterRetention()
                assertFalse(Files.exists(previous), "nothing names it any more")
            }
        }
    }
}
