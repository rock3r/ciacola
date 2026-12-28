package dev.sebastiano.ciacola.document

import java.io.IOException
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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Outside edits that meet a save, a failed save, a newer format or a damaged file. */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncOutsideEditsTest {
    private lateinit var root: Path
    private lateinit var target: Path
    private lateinit var recovery: Path
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-outside-edits")
        target = root.resolve("talk.deck.json")
        recovery = root.resolve("recovery")
        Files.writeString(target, deckText("Base"))
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun makeDoc(title: String): DeckDocument = DeckDocument(
        id = "sync-test",
        title = title,
        slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))),
    )

    private fun deckText(title: String): String = CanonicalJson.print(makeDoc(title))

    private fun replaceTarget(text: String) {
        val tmp = root.resolve("outside.tmp")
        Files.writeString(tmp, text)
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Fails the exchange of a save while [failing], as a full disk does: the deck file is not touched. */
    private class FailingExchange(var failing: Boolean = true) : AtomicFileOps by NativeAtomicFileOps {
        override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
            if (failing) throw IOException("Disk full")
            return NativeAtomicFileOps.exchange(pathA, pathB)
        }
    }

    @Test
    fun anOutsideEditThatLandsWhileASaveFinishesIsLoadedByTheNextPoll() = runBlocking {
        val sync = DeckFileSync(
            target,
            recovery,
            store,
            stepHook = { step -> if (step == SyncStep.WriteAfterQuarantine) replaceTarget(deckText("Outside")) },
        )
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            assertTrue(store.edit { makeDoc("Mine") })
            assertEquals(SyncState.Saved, sync.flushNow())

            assertEquals(SyncState.Saved, sync.pollExternalChangesNow())
            assertEquals("Outside", store.document.title)
            store.undo()
            assertEquals("Mine", store.document.title)
        } finally {
            sync.close()
        }
    }

    @Test
    fun retryFinishesAFailedOverwriteOfADamagedFileWithoutUnsavedEdits() = runBlocking {
        val ops = FailingExchange()
        val sync = DeckFileSync(target, recovery, store, fileOps = ops)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            replaceTarget("{ damaged")
            assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())
            assertTrue(sync.overwriteExternalInvalid().isSuccess)
            assertIs<SyncState.WriteFailed>(store.sync)
            assertFalse(store.isDirty)

            assertIs<SyncState.WriteFailed>(sync.retryUnresolvedTransaction(), "the disk is still full")
            assertEquals("{ damaged", Files.readString(target))

            ops.failing = false
            assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
            assertEquals(deckText("Base"), Files.readString(target))
        } finally {
            sync.close()
        }
    }

    @Test
    fun retryFinishesAFailedKeepMineAfterACancelledGesture() = runBlocking {
        val ops = FailingExchange()
        val sync = DeckFileSync(target, recovery, store, fileOps = ops)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            val gesture = checkNotNull(store.begin("Drag"))
            replaceTarget(deckText("Outside"))
            assertIs<SyncState.Conflict>(sync.pollExternalChangesNow())
            gesture.cancel()
            assertIs<SyncState.WriteFailed>(sync.keepMine())

            ops.failing = false
            assertEquals(SyncState.Saved, sync.retryUnresolvedTransaction())
            assertEquals("Base", store.document.title)
            assertEquals(deckText("Base"), Files.readString(target))
        } finally {
            sync.close()
        }
    }

    @Test
    fun theDeckIsWritableAgainWhenAFileInANewerFormatIsPutBack() = runBlocking {
        val sync = DeckFileSync(target, recovery, store)
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            for (restored in listOf("Base", "Other")) {
                replaceTarget("""{"format": 99, "id": "sync-test"}""")
                assertIs<SyncState.ReadOnly>(sync.pollExternalChangesNow())

                replaceTarget(deckText(restored))
                assertEquals(SyncState.Saved, sync.pollExternalChangesNow())
                assertEquals(restored, store.document.title)
            }
            assertTrue(store.edit { makeDoc("Mine") })
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(deckText("Mine"), Files.readString(target))
        } finally {
            sync.close()
        }
    }

    @Test
    fun aDeckThatAnotherStudioLockedSaysSoAgainAfterANewerFormat() = runBlocking {
        val first = DeckFileSync(target, root.resolve("first-recovery"), DeckDocumentStore())
        val sync = DeckFileSync(target, recovery, store)
        try {
            first.open()
            sync.open()
            val locked = assertIs<SyncState.ReadOnly>(store.sync)
            assertTrue("Another Studio" in locked.reason, locked.reason)
            for (restored in listOf("Base", "Other")) {
                replaceTarget("""{"format": 99, "id": "sync-test"}""")
                assertNotEquals<SyncState>(locked, sync.pollExternalChangesNow())

                replaceTarget(deckText(restored))
                assertEquals<SyncState>(locked, sync.pollExternalChangesNow())
                assertEquals(restored, store.document.title)
            }
        } finally {
            sync.close()
            first.close()
        }
    }

    private fun writeCopy(title: String): Path = root.resolve("copy.deck.json").also { Files.writeString(it, deckText(title)) }

    @Test
    fun aRecoveryCopyOpensInPlaceOfADamagedFileAndIsWrittenOnlyWhenAsked() = runBlocking {
        Files.writeString(target, "{ damaged")
        val sync = DeckFileSync(target, recovery, store)
        try {
            assertIs<DeckLoadState.Invalid>(sync.open())

            assertTrue(sync.openRecoveryCopy(writeCopy("Copy")))
            assertEquals(DeckLoadState.Loaded, store.load)
            assertEquals("Copy", store.document.title)
            assertIs<SyncState.ExternalInvalid>(sync.pollExternalChangesNow())
            assertIs<CloseFlushResult.HeldExternalInvalid>(sync.flushOnClose())
            assertEquals("{ damaged", Files.readString(target))

            assertTrue(sync.overwriteExternalInvalid().isSuccess)
            assertEquals(SyncState.Saved, store.sync)
            assertEquals(deckText("Copy"), Files.readString(target))
        } finally {
            sync.close()
        }
    }

    @Test
    fun aFixedFileReplacesTheRecoveryCopyThatWasOpenInItsPlace() = runBlocking {
        Files.writeString(target, "{ damaged")
        val sync = DeckFileSync(target, recovery, store)
        try {
            assertIs<DeckLoadState.Invalid>(sync.open())
            assertTrue(sync.openRecoveryCopy(writeCopy("Copy")))

            replaceTarget(deckText("Fixed"))
            assertEquals(SyncState.Saved, sync.pollExternalChangesNow())
            assertEquals("Fixed", store.document.title)
        } finally {
            sync.close()
        }
    }

    @Test
    fun aRecoveryCopyOpensReadOnlyInPlaceOfAFileInANewerFormat() = runBlocking {
        val newer = """{"format": 99, "id": "sync-test"}"""
        Files.writeString(target, newer)
        val sync = DeckFileSync(target, recovery, store)
        try {
            assertIs<DeckLoadState.ReadOnlyNewerFormat>(sync.open())

            assertTrue(sync.openRecoveryCopy(writeCopy("Copy")))
            assertEquals(DeckLoadState.Loaded, store.load)
            assertEquals("Copy", store.document.title)
            assertTrue(store.isReadOnly)
            assertEquals(newer, Files.readString(target))
        } finally {
            sync.close()
        }
    }
}
