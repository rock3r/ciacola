package dev.sebastiano.ciacola.document

import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A save on Windows stops between its steps. The next open always has a deck, and no version is lost. */
@OptIn(ExperimentalPathApi::class)
class WindowsInterruptedSaveTest {
    private val root: Path = Files.createTempDirectory("windows-interrupted").toRealPath()
    private val talks: Path = Files.createDirectory(root.resolve("talks"))
    private val deckFile: Path = talks.resolve("talk.deck.json")
    private val document: Path = talks.resolve("My talk.ciacola")
    private val recovery: Path = root.resolve("recovery")
    private val open = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        open.asReversed().forEach { it.close() }
        root.deleteRecursively()
    }

    private fun deck(title: String) =
        DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))

    private fun textOf(title: String): String = CanonicalJson.print(deck(title))

    private fun syncOf(file: Path, windows: FakeWindows, store: DeckDocumentStore): DeckFileSync =
        DeckFileSync(file, recovery, store, fileOps = windows.ops).also { open.add(it) }

    private fun close(closeable: AutoCloseable) {
        closeable.close()
        open.remove(closeable)
    }

    /** Saves [title] in the deck [file], and the computer stops after [step]. */
    private fun stopWhileSaving(file: Path, title: String, step: ReplaceStep) = runBlocking {
        val windows = FakeWindows()
        val store = DeckDocumentStore()
        val sync = syncOf(file, windows, store)
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertTrue(store.edit { it.copy(title = title) })
        windows.stopAfter = step
        assertFailsWith<PowerLoss> { sync.flushNow() }
        close(sync)
    }

    private fun displacedIn(folder: Path): List<Path> = Files.walk(folder).use { files ->
        files.filter { it.toString().endsWith(WindowsAtomicFileOps.DISPLACED_SUFFIX) }.toList()
    }

    @Test
    fun aDeckFileOpensAfterAStopAtEveryStep() = runBlocking {
        for (step in ReplaceStep.entries) {
            Files.writeString(deckFile, textOf("Base"))
            stopWhileSaving(deckFile, "My edit", step)
            assertEquals(step != ReplaceStep.HalfWay, Files.exists(deckFile), "$step")

            val store = DeckDocumentStore()
            val sync = syncOf(deckFile, FakeWindows(), store)
            assertEquals(DeckLoadState.Loaded, sync.open(), "$step")
            val isSaved = step == ReplaceStep.Installed || step == ReplaceStep.Finished
            assertEquals(if (isSaved) "My edit" else "Base", store.document.title, "$step")
            assertEquals(SyncState.Saved, store.sync, "$step")
            // The version that is not in the file is kept, and the user hears about an edit that was not saved.
            assertEquals(!isSaved, sync.recoveryNotices.any { it.kind == "unsaved_at_crash" }, "$step")
            val kept = sync.listQuarantineEntries().map { Files.readString(it.path) }
            assertTrue(textOf(if (isSaved) "Base" else "My edit") in kept, "$step")
            assertEquals(emptyList(), displacedIn(talks), "$step")

            assertTrue(store.edit { it.copy(title = "Next edit") })
            assertEquals(SyncState.Saved, sync.flushNow(), "$step")
            assertEquals(textOf("Next edit"), Files.readString(deckFile), "$step")
            close(sync)
            syncFolderOf(deckFile).deleteRecursively()
        }
    }

    @Test
    fun anotherFileAtThePlaceStaysAndTheOlderVersionIsKept() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        stopWhileSaving(deckFile, "My edit", ReplaceStep.HalfWay)
        Files.writeString(deckFile, textOf("From someone else"))

        val store = DeckDocumentStore()
        val sync = syncOf(deckFile, FakeWindows(), store)
        assertEquals(DeckLoadState.Loaded, sync.open())
        assertEquals("From someone else", store.document.title)
        val kept = sync.listQuarantineEntries().associate { it.kind to Files.readString(it.path) }
        assertEquals(textOf("My edit"), kept[QuarantineKind.Mine])
        assertEquals(textOf("Base"), kept[QuarantineKind.Unknown])
    }

    @Test
    fun aSaveOfAnotherStudioIsNotTouched() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        val first = syncOf(deckFile, FakeWindows(), DeckDocumentStore())
        first.open()
        // The first Studio is halfway in its save.
        val replacement = syncFolderOf(deckFile).resolve("save.tmp")
        val displaced = WindowsAtomicFileOps.displacedPathOf(replacement, deckFile)
        Files.move(deckFile, displaced)

        val windows = FakeWindows()
        val ops = windows.ops
        assertFalse(restoreDeckFile(deckFile, ops, waitMs = 0L))
        assertTrue(Files.exists(displaced), "only the Studio with the lock may move it")
        assertTrue(isDeckFileThere(deckFile, ops), "so nobody says that the file is gone")

        val end = Thread {
            Thread.sleep(200L)
            Files.move(displaced, deckFile)
        }
        end.start()
        val store = DeckDocumentStore()
        assertEquals(DeckLoadState.Loaded, syncOf(deckFile, windows, store).open(), "it waits for the end of the save")
        end.join()
        assertTrue(store.isReadOnly)
    }

    @Test
    fun aDeckFileThatCannotGoBackYetIsNotCalledGoneAndOpensLater() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        stopWhileSaving(deckFile, "My edit", ReplaceStep.HalfWay)
        val windows = FakeWindows()
        windows.moveError = { _, to -> if (to == deckFile) WindowsError.SHARING_VIOLATION else null }
        val store = DeckDocumentStore()
        val sync = syncOf(deckFile, windows, store)
        val invalid = assertIs<DeckLoadState.Invalid>(sync.open())
        assertEquals(listOf(NOT_BACK_YET_TEXT), invalid.errors.map { it.message })

        windows.moveError = { _, _ -> null }
        sync.pollExternalChangesNow()
        sync.pollExternalChangesNow()
        assertEquals(DeckLoadState.Loaded, store.load)
        assertEquals("Base", store.document.title)
    }

    @Test
    fun aDamagedDeckWithAnUnfinishedSaveLoadsWhenItIsCorrected() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        stopWhileSaving(deckFile, "My edit", ReplaceStep.Installed)
        Files.writeString(deckFile, "{ not a deck")
        val store = DeckDocumentStore()
        val sync = syncOf(deckFile, FakeWindows(), store)
        assertIs<DeckLoadState.Invalid>(sync.open())

        Files.writeString(deckFile, textOf("Corrected"))
        sync.pollExternalChangesNow()
        assertEquals(DeckLoadState.Loaded, store.load)
        assertEquals("Corrected", store.document.title)
        assertFalse(Files.exists(sync.journalFile))
    }

    @Test
    fun aSaveThatWindowsStopsHalfwayIsAFailedSaveAndWorksLater() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        val windows = FakeWindows()
        val store = DeckDocumentStore()
        val sync = syncOf(deckFile, windows, store)
        sync.open()
        assertTrue(store.edit { it.copy(title = "My edit") })
        windows.replaceErrors.add(WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2)
        windows.moveError = { _, to -> if (to == deckFile) WindowsError.SHARING_VIOLATION else null }
        val failure = assertIs<SyncState.WriteFailed>(sync.flushNow()).failure
        assertEquals(NOT_BACK_YET_TEXT, assertIs<WriteFailure.BeforeExchange>(failure).message)
        assertFalse(Files.exists(deckFile))

        windows.moveError = { _, _ -> null }
        assertEquals(SyncState.Saved, sync.flushNow())
        assertEquals(textOf("My edit"), Files.readString(deckFile))
        assertEquals(emptyList(), displacedIn(talks))
    }

    @Test
    fun aRefusedLastStepIsCleanedUpLater() = runBlocking {
        Files.writeString(deckFile, textOf("Base"))
        val windows = FakeWindows()
        val store = DeckDocumentStore()
        val sync = syncOf(deckFile, windows, store)
        sync.open()
        assertTrue(store.edit { it.copy(title = "My edit") })
        windows.moveError = { from, _ ->
            if (from.toString().endsWith(WindowsAtomicFileOps.DISPLACED_SUFFIX)) WindowsError.SHARING_VIOLATION else null
        }
        val failure = assertIs<SyncState.WriteFailed>(sync.flushNow()).failure
        assertIs<WriteFailure.AfterExchange>(failure)
        assertEquals(textOf("My edit"), Files.readString(deckFile))

        windows.moveError = { _, _ -> null }
        assertEquals(SyncState.Saved, sync.flushNow())
        val base = sync.listQuarantineEntries().single()
        assertEquals(QuarantineKind.Base, base.kind)
        assertEquals(textOf("Base"), Files.readString(base.path))
    }

    private fun writeDocument(title: String) {
        val entry = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, textOf(title).toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(entry), overwrite = true)
    }

    private fun titleIn(file: Path): String = CiacolaDocumentReader.open(file).use { reader ->
        assertIs<DeckDecodeResult.Success>(decodeDeckBytes(reader.readDeck())).document.title
    }

    private fun titleOfDeckFile(file: Path): String =
        assertIs<DeckDecodeResult.Success>(decodeDeckBytes(Files.readAllBytes(file))).document.title

    private fun opening(windows: FakeWindows): CiacolaDocumentOpening = opening(windows.ops)

    private fun opening(ops: AtomicFileOps): CiacolaDocumentOpening = openCiacolaDocument(
        document, root.resolve("data"), recovery, hasUnsavedEdits = { false },
        CiacolaDocumentSyncOptions(lockWaitMs = 0L, fileOps = ops),
    )

    private fun openDocument(windows: FakeWindows): CiacolaDocumentSync =
        assertIs<CiacolaDocumentOpening.Editable>(opening(windows)).sync.also { open.add(it) }

    /** Writes an edit into the unpacked deck file, and the computer stops while the document is replaced. */
    private fun stopWhileWritingTheDocument(step: ReplaceStep) {
        val windows = FakeWindows()
        val sync = openDocument(windows)
        Files.writeString(sync.deckFile, textOf("My longer edit"))
        windows.stopAfter = step
        assertFailsWith<PowerLoss> { runBlocking { sync.writeBackNow() } }
        close(sync)
    }

    @Test
    fun aDocumentOpensWithEveryEditAfterAStopAtEveryStep() {
        for (step in ReplaceStep.entries) {
            writeDocument("Base")
            stopWhileWritingTheDocument(step)
            assertEquals(step != ReplaceStep.HalfWay, Files.exists(document), "$step")
            assertTrue(isDeckFileThere(document, FakeWindows().ops), "$step")

            val sync = openDocument(FakeWindows())
            val isSaved = step == ReplaceStep.Installed || step == ReplaceStep.Finished
            assertEquals(if (isSaved) "My longer edit" else "Base", titleIn(document), "$step")
            assertEquals("My longer edit", titleOfDeckFile(sync.deckFile), "$step")
            assertEquals(CloseFlushResult.Clean, runBlocking { sync.writeBackNow() }, "$step")
            assertEquals("My longer edit", titleIn(document), "$step")
            assertEquals(emptyList(), displacedIn(talks), "$step")
            close(sync)
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun anotherDocumentAtThePlaceStaysAndTheOlderOneGetsAName() {
        writeDocument("Base")
        stopWhileWritingTheDocument(ReplaceStep.HalfWay)
        writeDocument("From someone else")

        val sync = openDocument(FakeWindows())
        assertIs<SyncState.Conflict>(sync.sync)
        assertEquals("From someone else", titleIn(document))
        assertEquals("Base", titleIn(talks.resolve("My talk (older version).ciacola")))
        assertEquals("My longer edit", titleOfDeckFile(sync.deckFile))
    }

    @Test
    fun aDocumentThatCannotGoBackYetIsNotCalledGone() {
        writeDocument("Base")
        stopWhileWritingTheDocument(ReplaceStep.HalfWay)
        val windows = FakeWindows()
        windows.moveError = { _, to -> if (to == document) WindowsError.SHARING_VIOLATION else null }
        val message = assertIs<CiacolaDocumentOpening.Unusable>(opening(windows)).message
        assertTrue(NOT_BACK_YET_TEXT in message, message)
        assertEquals(1, displacedIn(talks).size)
    }

    @Test
    fun aDocumentSaveThatWindowsStopsHalfwayWorksLater() = runBlocking {
        writeDocument("Base")
        val windows = FakeWindows()
        val sync = openDocument(windows)
        Files.writeString(sync.deckFile, textOf("My longer edit"))
        windows.replaceErrors.add(WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2)
        windows.moveError = { _, to -> if (to == document) WindowsError.SHARING_VIOLATION else null }
        val held = assertIs<CloseFlushResult.HeldWriteFailed>(sync.writeBackNow())
        assertEquals(NOT_BACK_YET_TEXT, assertIs<WriteFailure.BeforeExchange>(held.failure).message)

        windows.moveError = { _, _ -> null }
        sync.checkNow()
        assertEquals("Base", titleIn(document))
        assertEquals(CloseFlushResult.Clean, sync.writeBackNow())
        assertEquals("My longer edit", titleIn(document))
    }

    @Test
    fun aRefusedLastStepOfADocumentSaveIsStillASave() = runBlocking {
        writeDocument("Base")
        val windows = FakeWindows()
        val sync = openDocument(windows)
        Files.writeString(sync.deckFile, textOf("My longer edit"))
        windows.moveError = { from, _ ->
            if (from.toString().endsWith(WindowsAtomicFileOps.DISPLACED_SUFFIX)) WindowsError.SHARING_VIOLATION else null
        }
        assertEquals(CloseFlushResult.Clean, sync.writeBackNow())
        assertEquals("My longer edit", titleIn(document))
        assertEquals(listOf(document), Files.list(talks).use { it.toList() }, "no older version stays beside the document")
    }

    @Test
    fun editsInTheUnpackedDeckAreThereAfterAStop() {
        writeDocument("Base")
        val sync = openDocument(FakeWindows())
        val unpacked = sync.deckFile
        Files.writeString(unpacked, textOf("My first edit"))
        stopWhileSaving(unpacked, "My second edit", ReplaceStep.HalfWay)
        assertFalse(Files.exists(unpacked))
        close(sync)

        val again = openDocument(FakeWindows())
        assertEquals("My first edit", titleOfDeckFile(again.deckFile))
        assertEquals(SyncState.Dirty, again.sync)
    }

    @Test
    fun theUnpackedDeckComesBackAfterAStopWhileItWasReplaced() {
        writeDocument("Base")
        val sync = openDocument(FakeWindows())
        val unpacked = sync.deckFile
        close(sync)
        val folder = assertNotNull(unpacked.parent.parent)
        val incoming = Files.createDirectories(folder.resolve("incoming-1/deck"))
        Files.move(unpacked, WindowsAtomicFileOps.displacedPathOf(incoming.resolve("talk.deck.json"), unpacked))
        Files.delete(document)

        assertIs<CiacolaDocumentOpening.Unusable>(opening(FakeWindows()).also { if (it is CiacolaDocumentOpening.Editable) open.add(it.sync) })
        assertEquals("Base", titleOfDeckFile(unpacked))
    }

    /**
     * The document changes, and Studio replaces the unpacked deck. An agent writes that deck just before, and another
     * program then has the agent's version open, so Windows cannot move it.
     */
    private inner class LastMomentEdit(
        isHalfWay: Boolean = false,
        private val canRead: Boolean = true,
        isLastStepRefused: Boolean = true,
        agentTitle: String? = "From an agent",
        /** Another program writes this deck while the agent's version is not at its place. */
        otherTitle: String? = null,
    ) {
        private val windows = FakeWindows()
        private var isOpenElsewhere = false
        private var isNextReadRefused = false

        /** Gets the folder with the older deck file, right after the replace. */
        var afterReplace: (incoming: Path) -> Unit = {}
        val sync: CiacolaDocumentSync

        init {
            writeDocument("Base")
            val ops = object : AtomicFileOps by windows.ops {
                override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
                    if (pathB.fileName.toString() == "talk.deck.json" && "Theirs" in Files.readString(pathA)) {
                        if (agentTitle != null) Files.writeString(pathB, textOf(agentTitle))
                        isOpenElsewhere = isLastStepRefused
                        isNextReadRefused = !canRead
                        if (otherTitle != null) windows.onHalfWay = { Files.writeString(pathB, textOf(otherTitle)) }
                        if (isHalfWay) windows.replaceErrors.add(WindowsError.UNABLE_TO_MOVE_REPLACEMENT_2)
                        return windows.ops.exchange(pathA, pathB).also { afterReplace(pathA.parent.parent) }
                    }
                    return windows.ops.exchange(pathA, pathB)
                }

                override fun <T> retryWhileBusy(block: () -> T): T {
                    if (!isNextReadRefused) return block()
                    isNextReadRefused = false
                    throw FileSystemException("in use")
                }
            }
            windows.moveError = { from, _ ->
                val isOlder = from.toString().endsWith(WindowsAtomicFileOps.DISPLACED_SUFFIX)
                if (isOpenElsewhere && isOlder) WindowsError.SHARING_VIOLATION else null
            }
            sync = assertIs<CiacolaDocumentOpening.Editable>(opening(ops)).sync.also { open.add(it) }
            writeDocument("Theirs")
        }
    }

    private fun recoveredTitles(): List<String> = if (!Files.isDirectory(recovery)) emptyList() else Files.walk(recovery).use { files ->
        files.filter { it.toString().endsWith(".deck.json") }.toList().map(::titleOfDeckFile)
    }

    @Test
    fun anEditInTheLastMomentIsKeptWhenWindowsRefusesTheLastStep() = runBlocking {
        for (isHalfWay in listOf(false, true)) {
            val sync = LastMomentEdit(isHalfWay).sync
            assertEquals(SyncState.Saved, sync.checkNow(), "half way: $isHalfWay")
            assertEquals("Theirs", titleOfDeckFile(sync.deckFile))
            assertEquals(listOf("From an agent"), recoveredTitles(), "half way: $isHalfWay")
            close(sync)
            recovery.deleteRecursively()
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun anEditInTheLastMomentGoesBackWhenItsRecoveryCopyFails() = runBlocking {
        // No folder can be made there.
        Files.writeString(recovery, "")
        for (isHalfWay in listOf(false, true)) {
            val sync = LastMomentEdit(isHalfWay).sync
            assertIs<SyncState.Conflict>(sync.checkNow(), "half way: $isHalfWay")
            assertEquals("From an agent", titleOfDeckFile(sync.deckFile), "half way: $isHalfWay")
            close(sync)
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun anEditInTheLastMomentThatCannotBeReadIsKeptLater() = runBlocking {
        for (isHalfWay in listOf(false, true)) {
            for (isRestart in listOf(false, true)) {
                val case = "half way: $isHalfWay, restart: $isRestart"
                var sync = LastMomentEdit(isHalfWay, canRead = false).sync
                assertEquals(SyncState.Saved, sync.checkNow(), case)
                assertEquals("Theirs", titleOfDeckFile(sync.deckFile), case)
                assertEquals(emptyList(), recoveredTitles(), case)
                if (isRestart) {
                    close(sync)
                    sync = openDocument(FakeWindows())
                }
                sync.checkNow()
                assertEquals(listOf("From an agent"), recoveredTitles(), case)
                assertEquals(emptyList(), displacedIn(root), case)
                close(sync)
                recovery.deleteRecursively()
                root.resolve("data").deleteRecursively()
            }
        }
    }

    @Test
    fun anOlderDeckThatCannotBeReadAfterACompleteReplaceIsKeptLater() = runBlocking {
        for (isRestart in listOf(false, true)) {
            var sync = LastMomentEdit(canRead = false, isLastStepRefused = false).sync
            assertEquals(SyncState.Saved, sync.checkNow(), "restart: $isRestart")
            assertEquals("Theirs", titleOfDeckFile(sync.deckFile), "restart: $isRestart")
            assertEquals(emptyList(), recoveredTitles(), "restart: $isRestart")
            if (isRestart) {
                close(sync)
                sync = openDocument(FakeWindows())
            }
            sync.checkNow()
            assertEquals(listOf("From an agent"), recoveredTitles(), "restart: $isRestart")
            assertEquals(emptyList(), incomingFolders(), "restart: $isRestart")
            close(sync)
            recovery.deleteRecursively()
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun anEditInTheLastMomentIsKeptWhenStudioStopsAfterTheReplace() = runBlocking {
        for (agentTitle in listOf("From an agent", null)) {
            val edit = LastMomentEdit(isLastStepRefused = false, agentTitle = agentTitle)
            edit.afterReplace = { incoming ->
                // The files as a stop at this moment leaves them.
                incoming.toFile().copyRecursively(incoming.resolveSibling("incoming-stopped").toFile())
            }
            edit.sync.checkNow()
            close(edit.sync)
            recovery.deleteRecursively()
            assertEquals(listOf("incoming-stopped"), incomingFolders())

            val again = openDocument(FakeWindows())
            again.checkNow()
            assertEquals("Theirs", titleOfDeckFile(again.deckFile))
            assertEquals(listOfNotNull(agentTitle), recoveredTitles(), "a version without a change needs no copy")
            assertEquals(emptyList(), incomingFolders())
            close(again)
            recovery.deleteRecursively()
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun twoEditsInTheLastMomentAreBothKept() = runBlocking {
        for (isLastStepRefused in listOf(false, true)) {
            val case = "last step refused: $isLastStepRefused"
            val sync = LastMomentEdit(true, isLastStepRefused = isLastStepRefused, otherTitle = "From another program").sync
            assertEquals(SyncState.Saved, sync.checkNow(), case)
            assertEquals("Theirs", titleOfDeckFile(sync.deckFile), case)
            assertEquals(listOf("From an agent", "From another program"), recoveredTitles().sorted(), case)
            assertEquals(emptyList(), incomingFolders(), case)
            close(sync)
            recovery.deleteRecursively()
            root.resolve("data").deleteRecursively()
        }
    }

    @Test
    fun theFirstOfTwoEditsIsKeptLaterWhenRecoveryCopiesFail() = runBlocking {
        for (isLastStepRefused in listOf(false, true)) {
            for (isRestart in listOf(false, true)) {
                val case = "last step refused: $isLastStepRefused, restart: $isRestart"
                // No folder can be made there.
                Files.writeString(recovery, "")
                var sync = LastMomentEdit(true, isLastStepRefused = isLastStepRefused, otherTitle = "From another program").sync
                assertIs<SyncState.Conflict>(sync.checkNow(), case)
                assertEquals("From another program", titleOfDeckFile(sync.deckFile), case)

                Files.delete(recovery)
                if (isRestart) {
                    close(sync)
                    sync = openDocument(FakeWindows())
                }
                sync.checkNow()
                assertEquals("From another program", titleOfDeckFile(sync.deckFile), case)
                assertEquals(listOf("From an agent"), recoveredTitles(), case)
                assertEquals(emptyList(), incomingFolders(), case)
                close(sync)
                recovery.deleteRecursively()
                root.resolve("data").deleteRecursively()
            }
        }
    }

    /** File code of a computer that stops after [step], while Studio replaces the unpacked deck with "Theirs". */
    private fun stopWhileReplacing(step: ReplaceStep, agentTitle: String?): AtomicFileOps {
        val windows = FakeWindows()
        return object : AtomicFileOps by windows.ops {
            override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
                if (pathB.fileName.toString() != "talk.deck.json" || "Theirs" !in Files.readString(pathA)) return windows.ops.exchange(pathA, pathB)
                if (agentTitle != null) Files.writeString(pathB, textOf(agentTitle))
                windows.stopAfter = step
                try {
                    return windows.ops.exchange(pathA, pathB)
                } catch (e: PowerLoss) {
                    // The test goes on after the stop and deletes this folder. A stopped computer does not.
                    val incoming = pathA.parent.parent
                    incoming.toFile().copyRecursively(incoming.resolveSibling("incoming-stopped-${System.nanoTime()}").toFile())
                    throw e
                }
            }
        }
    }

    @Test
    fun anEditInTheLastMomentIsKeptAfterAStopAtEveryStep() = runBlocking {
        for (agentTitle in listOf("From an agent", null)) for (first in ReplaceStep.entries) for (second in listOf(null) + ReplaceStep.entries) {
            for (canReplace in listOf(true, false)) {
                val case = "agent: $agentTitle, first stop: $first, second stop: $second, can replace: $canReplace"
                writeDocument("Base")
                val sync = assertIs<CiacolaDocumentOpening.Editable>(opening(stopWhileReplacing(first, agentTitle))).sync.also { open.add(it) }
                writeDocument("Theirs")
                assertFailsWith<PowerLoss>(case) { sync.checkNow() }
                close(sync)
                if (second != null) assertFailsWith<PowerLoss>(case) { opening(stopWhileReplacing(second, agentTitle = null)) }

                val windows = FakeWindows()
                if (!canReplace) windows.replaceErrors.add(WindowsError.NOT_SUPPORTED)
                val again = openDocument(windows)
                again.checkNow()
                assertEquals("Theirs", titleOfDeckFile(again.deckFile), case)
                assertEquals(listOfNotNull(agentTitle), recoveredTitles(), case)
                assertEquals(emptyList(), incomingFolders(), case)
                assertEquals(SyncState.Saved, again.sync, case)
                close(again)
                recovery.deleteRecursively()
                root.resolve("data").deleteRecursively()
            }
        }
    }

    @Test
    fun anEditAfterAStopIsKeptToo() = runBlocking {
        for (step in ReplaceStep.entries) {
            writeDocument("Base")
            val sync = assertIs<CiacolaDocumentOpening.Editable>(opening(stopWhileReplacing(step, agentTitle = null))).sync.also { open.add(it) }
            writeDocument("Theirs")
            assertFailsWith<PowerLoss>("$step") { sync.checkNow() }
            close(sync)
            Files.writeString(sync.deckFile, textOf("From an agent"))

            val again = openDocument(FakeWindows())
            again.checkNow()
            assertEquals("Theirs", titleOfDeckFile(again.deckFile), "$step")
            assertEquals(listOf("From an agent"), recoveredTitles(), "$step")
            close(again)
            recovery.deleteRecursively()
            root.resolve("data").deleteRecursively()
        }
    }

    private fun incomingFolders(): List<String> = Files.walk(root.resolve("data")).use { files ->
        files.map { it.fileName.toString() }.filter { it.startsWith("incoming-") }.toList()
    }
}
