package dev.sebastiano.ciacola.document

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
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

/** Which recovery copies Studio offers by itself: only the ones with edits that the deck file does not have. */
@OptIn(ExperimentalPathApi::class)
class RecoveryCopiesWithUnsavedEditsTest {
    private lateinit var root: Path
    private lateinit var target: Path

    private class FixedClock(var wallMs: Long) : SyncClock {
        override fun wallTimeMillis(): Long = wallMs
        override fun monotonicTimeMillis(): Long = wallMs
    }

    private val clock = FixedClock(wallMs = COPY_TIME)

    @BeforeTest
    fun setUp() {
        root = Files.createTempDirectory("recovery-unsaved-edits")
        target = root.resolve("talk.deck.json")
        writeDeck("Saved")
    }

    @AfterTest
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s0", beats = listOf(BeatSpec()))))

    private fun writeDeck(title: String, at: Long = COPY_TIME - 60_000) = writeDeckText(CanonicalJson.print(deck(title)), at)

    private fun writeDeckText(text: String, at: Long = COPY_TIME - 60_000) {
        Files.writeString(target, text)
        Files.setLastModifiedTime(target, FileTime.fromMillis(at))
    }

    private fun newSync(stepHook: suspend (SyncStep) -> Unit = {}) =
        DeckFileSync(target, root.resolve("recovery"), DeckDocumentStore(), clock = clock, stepHook = stepHook)

    /** Edits the deck, and closes it with a copy of the edits instead of a save. */
    private fun closeWithCopy(title: String = "Unsaved", label: String = CLOSE_RECOVERY_LABEL): Path = runBlocking {
        newSync().use { sync ->
            sync.open()
            sync.store.edit { deck(title) }
            sync.saveRecoveryCopy(label).getOrThrow()
        }
    }

    private fun <T> reopened(block: suspend (DeckFileSync) -> T): T = newSync().use { sync ->
        runBlocking {
            sync.open()
            block(sync)
        }
    }

    private fun offered(): List<Path> = reopened { it.recoveryCopiesWithUnsavedEdits() }

    @Test
    fun aCopyFromCloseIsOfferedUntilTheAuthorHasSeenIt() {
        val copy = closeWithCopy()
        assertEquals(listOf(copy), offered())
        assertEquals(listOf(copy), offered(), "nobody opened or dismissed it")

        reopened { it.rememberSeenCopies(listOf(copy)) }

        assertEquals(emptyList(), offered())
        assertEquals(listOf(copy), reopened { it.listRecoveryCopies() }, "the picker still has it")
    }

    @Test
    fun aCopyWithTheDeckOfTheFileIsNotOffered() {
        closeWithCopy()
        // The same deck, not in Studio's own format.
        writeDeckText(CanonicalJson.print(deck("Unsaved")).replace("\n", "\n "))
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aCopyIsNotOfferedAfterALaterChangeOfTheFile() {
        closeWithCopy()
        writeDeck("Later work", at = COPY_TIME + 1_000)
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aSafetyCopyOrADamagedCopyIsNotOffered() {
        closeWithCopy(label = "mine-before-take-theirs")
        closeWithCopy(label = "manual")
        Files.writeString(closeWithCopy(), "{ damaged")
        assertEquals(emptyList(), offered())
    }

    /** Studio crashes at [step] while it saves [title]. The new version was written at [savedAt]. */
    private fun crashWhileSaving(title: String, step: SyncStep = SyncStep.WriteAfterJournal, savedAt: Long = COPY_TIME) {
        val crash = IllegalStateException("crash")
        newSync(stepHook = { if (it == step) throw crash }).use { sync ->
            runBlocking {
                sync.open()
                sync.store.edit { deck(title) }
                assertFailsWith<IllegalStateException> { sync.flushNow() }
            }
            val newVersion = SyncFilesHelper.listStrayTmpFiles(sync.syncDir).single()
            Files.setLastModifiedTime(newVersion, FileTime.fromMillis(savedAt))
        }
        clock.wallMs += 3_600_000 // The author opens Studio again an hour later.
    }

    @Test
    fun theEditOfACrashedSaveIsOfferedOnEachOpen() {
        crashWhileSaving("Crashed")

        val copy = offered().single()
        assertEquals(CanonicalJson.print(deck("Crashed")), Files.readString(copy))
        assertEquals(listOf(copy), offered(), "the next open still finds it")
    }

    @Test
    fun aCrashBeforeTheJournalIsOfferedOnEachOpen() {
        for (step in listOf(SyncStep.WriteAfterTmp, SyncStep.WriteAfterMeta)) {
            crashWhileSaving("Crashed at $step", step)

            val copy = offered().single()
            assertEquals(CanonicalJson.print(deck("Crashed at $step")), Files.readString(copy))
            assertEquals(listOf(copy), offered(), "the next open still finds it: $step")
            reopened { it.rememberSeenCopies(listOf(copy)) }
        }
    }

    @Test
    fun aCrashedEditIsNotOfferedWhenTheFileChangedBeforeStudioOpenedAgain() {
        for (step in listOf(SyncStep.WriteAfterTmp, SyncStep.WriteAfterMeta, SyncStep.WriteAfterJournal)) {
            writeDeck("Saved")
            crashWhileSaving("Crashed at $step", step)
            writeDeck("Later work", at = COPY_TIME + 60_000)
            assertEquals(emptyList(), offered(), "$step")
        }
    }

    @Test
    fun aCrashedEditIsNotOfferedOverAnotherFileWithAnOldDate() {
        crashWhileSaving("Crashed")
        writeDeck("Another version", at = COPY_TIME - 120_000)
        assertEquals(emptyList(), offered())
    }

    @Test
    fun nothingIsOfferedWhenTheOrderIsNotKnown() {
        crashWhileSaving("Crashed", SyncStep.WriteAfterTmp, savedAt = COPY_TIME - 60_000)
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aSaveAfterTheCrashEndsTheOffer() {
        crashWhileSaving("Crashed")
        assertEquals(1, offered().size)

        reopened { sync ->
            sync.store.edit { deck("New work") }
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(emptyList(), sync.recoveryCopiesWithUnsavedEdits())
        }
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aCopyDismissedInTheListIsNotOffered() {
        crashWhileSaving("Crashed")
        val copy = offered().single()
        reopened { assertTrue(it.dismissQuarantineEntry(copy.fileName.toString())) }
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aFinishedSaveOffersNothing() {
        reopened { sync ->
            sync.store.edit { deck("Second") }
            assertEquals(SyncState.Saved, sync.flushNow())
            assertEquals(1, sync.listQuarantineEntries().size, "the version before the save")
            assertEquals(emptyList(), sync.recoveryCopiesWithUnsavedEdits())
        }
        assertEquals(emptyList(), offered())
    }

    /** A save of Studio replaces a version of another program, and Studio closes without an answer. */
    private fun replaceOutsideVersion(): Path {
        var replaced = false
        return newSync(
            stepHook = {
                if (it == SyncStep.WriteAfterCheck && !replaced) {
                    replaced = true
                    writeDeck("Outside")
                }
            },
        ).use { sync ->
            runBlocking {
                sync.open()
                sync.store.edit { deck("Mine") }
                sync.flushNow()
                Path.of(assertIs<SyncState.Conflict>(sync.store.sync).info.theirsPath)
            }
        }
    }

    @Test
    fun aReplacedOutsideVersionIsOfferedByTheConflictOnly() {
        val theirs = replaceOutsideVersion()
        repeat(2) {
            reopened { sync ->
                assertEquals(theirs.toString(), assertIs<SyncState.Conflict>(sync.store.sync).info.theirsPath)
                assertEquals(emptyList(), sync.recoveryCopiesWithUnsavedEdits(), "one banner for one thing")
            }
        }
        reopened { sync ->
            sync.keepMine()
            assertEquals(emptyList(), sync.recoveryCopiesWithUnsavedEdits(), "the author has chosen")
        }
        assertEquals(emptyList(), offered())
    }

    @Test
    fun aReplacedOutsideVersionIsNotOfferedAfterALaterOutsideChange() {
        replaceOutsideVersion()
        // Older than the file in quarantine: here the date must not decide.
        writeDeck("Later work", at = COPY_TIME - 120_000)
        reopened { sync ->
            assertEquals(SyncState.Saved, sync.store.sync)
            assertEquals(emptyList(), sync.recoveryCopiesWithUnsavedEdits())
        }
    }

    private companion object {
        const val COPY_TIME = 1_700_000_000_000L
    }
}
