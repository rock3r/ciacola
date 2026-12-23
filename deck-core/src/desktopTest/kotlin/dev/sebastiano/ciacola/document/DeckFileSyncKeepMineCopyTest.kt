package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Keep Studio Version keeps the other program's version for good, not only until the next sweep. */
@OptIn(ExperimentalPathApi::class)
class DeckFileSyncKeepMineCopyTest {
    private class ManualClock(var now: Long = 1_000_000L) : SyncClock {
        override fun wallTimeMillis(): Long = now
        override fun monotonicTimeMillis(): Long = now
    }

    private lateinit var root: Path
    private lateinit var target: Path
    private lateinit var recovery: Path
    private val clock = ManualClock()
    private val store = DeckDocumentStore()

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("deck-keep-mine-copy")
        target = root.resolve("talk.deck.json")
        recovery = root.resolve("recovery")
        Files.writeString(target, CanonicalJson.print(makeDoc("Base")))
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

    /** Not Studio's own formatting, so a copy that was parsed and printed again would differ. */
    private fun otherProgramText(title: String): String = CanonicalJson.print(makeDoc(title)) + "\n\n"

    private suspend fun sweepAfterRetention(sync: DeckFileSync) {
        sync.sweepNow()
        clock.now += DeckFileSync.DEFAULT_RETENTION_MS + 60_000L
        sync.sweepNow()
    }

    private suspend fun openUnwrittenConflict(sync: DeckFileSync) {
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertTrue(store.edit { makeDoc("Mine") })
        Files.writeString(target, otherProgramText("Theirs"))
        assertEquals(ConflictKind.Unwritten, assertIs<SyncState.Conflict>(sync.flushNow()).info.kind)
    }

    @Test
    fun theOtherVersionIsStillInRecoveryAfterTheSweep() = runBlocking {
        val sync = DeckFileSync(target, recovery, store, clock = clock)
        try {
            openUnwrittenConflict(sync)

            val reported = mutableListOf<Path>()
            assertEquals(SyncState.Saved, sync.keepMine(onRecoveryCopy = { reported.add(it) }))
            assertEquals(CanonicalJson.print(makeDoc("Mine")), Files.readString(target))
            sweepAfterRetention(sync)

            assertTrue(sync.listQuarantineEntries(includeDismissed = true).isEmpty(), "the sweep deletes the .base file")
            val copy = sync.listRecoveryCopies().single()
            assertEquals(listOf(copy), reported)
            assertEquals(otherProgramText("Theirs"), Files.readString(copy))
        } finally {
            sync.close()
        }
    }

    @Test
    fun nothingIsOverwrittenWhenTheCopyCannotBeSaved() = runBlocking {
        var failRecoveryWrite = true
        val guardedOps = object : AtomicFileOps by NativeAtomicFileOps {
            override fun writeFileAndFsync(path: Path, bytes: ByteArray) {
                if (failRecoveryWrite && path.startsWith(recovery)) throw IOException("Recovery folder is read-only")
                NativeAtomicFileOps.writeFileAndFsync(path, bytes)
            }
        }
        val sync = DeckFileSync(target, recovery, store, fileOps = guardedOps, clock = clock)
        try {
            openUnwrittenConflict(sync)

            assertFailsWith<IOException> { sync.keepMine() }
            assertIs<SyncState.Conflict>(store.sync, "the conflict stays open, so the author can choose again")
            assertEquals(otherProgramText("Theirs"), Files.readString(target))

            failRecoveryWrite = false
            assertEquals(SyncState.Saved, sync.keepMine())
            assertEquals(otherProgramText("Theirs"), Files.readString(sync.listRecoveryCopies().single()))
        } finally {
            sync.close()
        }
    }

    /** The other kind of conflict needs no copy: its quarantine file is not deleted by age alone. */
    @Test
    fun aVersionThatStudioSavedOverStaysInQuarantineAfterTheSweep() = runBlocking {
        var race = true
        val sync = DeckFileSync(
            target,
            recovery,
            store,
            clock = clock,
            stepHook = { step ->
                if (race && step == SyncStep.WriteAfterCheck) {
                    race = false
                    Files.writeString(target, otherProgramText("Theirs"))
                }
            },
        )
        try {
            assertEquals(DeckLoadState.Loaded, sync.open())
            assertTrue(store.edit { makeDoc("Mine") })
            assertEquals(ConflictKind.Overwrote, assertIs<SyncState.Conflict>(sync.flushNow()).info.kind)

            assertEquals(SyncState.Saved, sync.keepMine())
            sweepAfterRetention(sync)

            val kept = sync.listQuarantineEntries().single()
            assertEquals(QuarantineKind.Theirs, kept.kind)
            assertEquals(otherProgramText("Theirs"), Files.readString(kept.path))
        } finally {
            sync.close()
        }
    }
}
