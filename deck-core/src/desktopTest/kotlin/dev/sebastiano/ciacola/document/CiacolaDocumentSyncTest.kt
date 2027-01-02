package dev.sebastiano.ciacola.document

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assume.assumeTrue
import org.junit.AssumptionViolatedException

/** Edits of the unpacked deck go back into the `.ciacola` document, and no version is ever lost. */
@OptIn(ExperimentalPathApi::class)
class CiacolaDocumentSyncTest {
    private val root: Path = Files.createTempDirectory("ciacola-document-sync").toRealPath()
    private val document: Path = Files.createDirectories(root.resolve("talks")).resolve("My talk.ciacola")
    private val dataDir: Path = root.resolve("data")
    private val recovery: Path = root.resolve("recovery")
    private val openDecks = mutableListOf<OpenDeck>()

    /** The time that the quiet time is measured with. It only moves when a test moves it. */
    private val now = AtomicLong(1_000_000L)
    private val diskIsFull = AtomicBoolean(false)
    private val failedExchanges = AtomicInteger()
    private val options = CiacolaDocumentSyncOptions(
        clock = object : SyncClock {
            override fun wallTimeMillis(): Long = System.currentTimeMillis()
            override fun monotonicTimeMillis(): Long = now.get()
        },
        quietTimeMs = { QUIET_MS },
        pollIntervalMs = 10L,
        lockWaitMs = 0L,
        fileOps = object : AtomicFileOps by NativeAtomicFileOps {
            override fun atomicMove(from: Path, to: Path) {
                if (diskIsFull.get() && to == document) throw IOException("The disk is full")
                NativeAtomicFileOps.atomicMove(from, to)
            }

            override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult =
                if (diskIsFull.get() && pathB == document) {
                    failedExchanges.incrementAndGet()
                    AtomicExchangeResult.Failed(28, "The disk is full")
                } else {
                    NativeAtomicFileOps.exchange(pathA, pathB)
                }
        },
    )

    @AfterTest
    fun tearDown() {
        openDecks.toList().forEach { it.crash() }
        root.deleteRecursively()
    }

    /** One document in one Studio. */
    private inner class OpenDeck(
        val sync: CiacolaDocumentSync,
        val store: DeckDocumentStore,
        checkLoad: (DeckLoadState) -> Unit = { assertEquals(DeckLoadState.Loaded, it) },
    ) {
        val fileSync = DeckFileSync(sync.deckFile, recovery, store, debounceMs = 10L, pollIntervalMs = 10L)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        init {
            openDecks += this
            checkLoad(runBlocking { fileSync.open() })
            fileSync.startBackgroundSync(scope)
            sync.startBackgroundSync(scope)
        }

        val title: String get() = store.document.title

        fun edit(title: String) = store.edit { it.copy(title = title) }

        /** The edit is in the unpacked file, and the state file says so. */
        fun editAndWait(title: String) {
            edit(title)
            waitUntil("the edit is noticed") { !store.isDirty && sync.sync != SyncState.Saved && storedState().notWrittenBack }
        }

        /** Moves the time on until Studio wrote the document by itself. */
        fun waitForWriteBack() = waitUntil("the document is written") {
            now.addAndGet(QUIET_MS)
            sync.sync == SyncState.Saved
        }

        /** Releases everything and saves nothing. */
        fun crash() {
            // Work that runs now ends first, so that a test can change the files after this.
            runBlocking { checkNotNull(scope.coroutineContext[Job]).cancelAndJoin() }
            fileSync.close()
            sync.close()
            openDecks -= this
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) = runBlocking {
        runCatching { withTimeout(20_000) { while (!condition()) delay(5) } }.getOrElse { throw AssertionError("Not true in time: $what", it) }
    }

    private fun opening(store: DeckDocumentStore = DeckDocumentStore()) =
        openCiacolaDocument(document, dataDir, recovery, hasUnsavedEdits = { store.isDirty }, options)

    private fun openDeck(): OpenDeck {
        val store = DeckDocumentStore()
        return OpenDeck(assertIs<CiacolaDocumentOpening.Editable>(opening(store)).sync, store)
    }

    private fun writeDocument(
        title: String,
        vararg files: Pair<String, String>,
        unknown: Map<String, JsonPrimitive> = emptyMap(),
        id: String = "talk",
    ) {
        val deck = DeckDocument(id = id, title = title, slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec()))))
        val entries = files.map { (name, text) -> CiacolaDocumentEntry.ofBytes(name, text.toByteArray()) } +
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck).toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(unknownFields = unknown), entries, overwrite = true)
    }

    private fun titleIn(file: Path = document): String = CiacolaDocumentReader.open(file).use { reader ->
        assertIs<DeckDecodeResult.Success>(decodeDeckBytes(reader.readDeck())).document.title
    }

    private fun briefInDocument(): String? = CiacolaDocumentReader.open(document).use { reader ->
        if ("brief.md" in reader.entryNames) reader.readBytes("brief.md").decodeToString() else null
    }

    private fun idInDocument(): String = CiacolaDocumentReader.open(document).use { reader ->
        assertIs<DeckDecodeResult.Success>(decodeDeckBytes(reader.readDeck())).document.id
    }

    /** Changes the id in the unpacked deck file, as an agent does, and waits until the document has it. */
    private fun changeIdOutside(deck: OpenDeck, id: String, edit: (DeckDocument) -> DeckDocument = { it }) {
        val changed = Files.writeString(root.resolve("changed.json"), CanonicalJson.print(edit(deck.store.document).copy(id = id)))
        NativeAtomicFileOps.atomicMove(changed, deck.sync.deckFile)
        waitUntil("Studio loads the new id") { deck.store.document.id == id }
        waitUntil("the change is noticed") { deck.sync.sync == SyncState.Dirty }
        deck.waitForWriteBack()
        assertEquals(id, idInDocument())
    }

    private fun stateFile(): Path = workingCopyFolder(dataDir, document).resolve("working-copy.json")

    private fun storedState(): WorkingCopyState = stateJson.decodeFromString(WorkingCopyState.serializer(), Files.readString(stateFile()))

    private val stateJson = Json { encodeDefaults = true }

    private fun fullCopies(): List<Path> {
        val folder = SyncFilesHelper.deckRecoveryDir(recovery, document)
        if (!Files.isDirectory(folder)) return emptyList()
        return Files.list(folder).use { all -> all.filter { isCiacolaDocument(it) }.toList() }
    }

    @Test
    fun `an edit reaches the document after the quiet time, and is there when it opens again`() {
        writeDocument("Old")
        val first = openDeck()
        first.editAndWait("New")
        assertEquals("Old", titleIn(), "the quiet time is not over")

        first.waitForWriteBack()
        assertEquals("New", titleIn())
        assertEquals(false, storedState().notWrittenBack)
        first.crash()

        assertEquals("New", openDeck().title)
    }

    @Test
    fun `a changed image is written back too, and unknown entries stay`() {
        writeDocument("Talk", "assets/a.png" to "old", "voice/take.bin" to "sound", unknown = mapOf("color" to JsonPrimitive("red")))
        val deck = openDeck()
        Files.writeString(deck.sync.deckFile.resolveSibling("talk.assets").resolve("a.png"), "new image")
        waitUntil("the image is noticed") { deck.sync.sync == SyncState.Dirty }
        deck.waitForWriteBack()

        CiacolaDocumentReader.open(document).use {
            assertEquals("new image", it.readBytes("assets/a.png").decodeToString())
            assertEquals("sound", it.readBytes("voice/take.bin").decodeToString())
            assertEquals(mapOf("color" to JsonPrimitive("red")), it.manifest.unknownFields)
        }
    }

    @Test
    fun `the brief stays in the document when the deck id changes`() {
        writeDocument("Talk", "brief.md" to "# Brief")
        val deck = openDeck()
        changeIdOutside(deck, "talk-2")
        assertEquals("# Brief", briefInDocument())
        deck.crash()

        // Another computer has no unpacked files yet.
        dataDir.deleteRecursively()
        val again = openDeck()
        assertEquals("talk-2", again.store.document.id)
        assertEquals("# Brief", Files.readString(checkNotNull(existingDeckBrief(again.sync.deckFile, "talk-2"))))
        again.editAndWait("New")
        again.waitForWriteBack()
        assertEquals("# Brief", briefInDocument())
    }

    @Test
    fun `the brief stays when the id changes again after the document changed outside`() {
        writeDocument("Talk", "brief.md" to "# Old")
        val deck = openDeck()
        writeDocument("Theirs", "brief.md" to "# New", id = "talk-2")
        waitUntil("the changed document loads") { deck.store.document.id == "talk-2" && deck.sync.sync == SyncState.Saved }

        changeIdOutside(deck, "talk-3")
        assertEquals("# New", briefInDocument())

        // Without unsaved edits, a document without a brief takes the old one away.
        writeDocument("No brief", id = "talk-4")
        waitUntil("the document without a brief loads") { deck.title == "No brief" && deck.sync.sync == SyncState.Saved }
        assertNull(existingDeckBrief(deck.sync.deckFile, "talk-4"))
    }

    private fun entriesInDocument(): Map<String, String> = CiacolaDocumentReader.open(document).use { reader ->
        reader.entryNames.filter { it != CiacolaDocumentFormat.DECK_ENTRY }.associateWith { reader.readBytes(it).decodeToString() }
    }

    private fun withImage(deck: DeckDocument, src: String) =
        deck.copy(slides = deck.slides.map { it.copy(background = Fill.Image(image = ImageFillSpec(src))) })

    @Test
    fun `images that an agent put in a folder with the new id stay when the id changes again`() {
        writeDocument("Talk")
        val deck = openDeck()
        val folder = Files.createDirectory(deck.sync.deckFile.resolveSibling("talk-2.assets"))
        Files.writeString(folder.resolve("used.png"), "used")
        Files.writeString(folder.resolve("unused.png"), "unused")
        changeIdOutside(deck, "talk-2") { withImage(it, "used.png") }
        val images = mapOf("assets/used.png" to "used", "assets/unused.png" to "unused")
        assertEquals(images, entriesInDocument())

        changeIdOutside(deck, "talk-3")
        assertEquals(images, entriesInDocument())
        deck.crash()

        // At the next open, they are in the one folder that Studio uses.
        val again = openDeck()
        assertEquals(SyncState.Saved, again.sync.sync)
        val assets = again.sync.deckFile.resolveSibling("talk.assets")
        assertEquals("used", Files.readString(assets.resolve("used.png")))
        assertEquals("unused", Files.readString(assets.resolve("unused.png")))
        assertFalse(Files.exists(folder))
        assertEquals(SyncState.Saved, runBlocking { again.sync.checkNow() }, "moving them is no edit")
    }

    @Test
    fun `an image that is a link to another image of its folder stays when both move`() {
        writeDocument("Talk")
        val deck = openDeck()
        val folder = Files.createDirectory(deck.sync.deckFile.resolveSibling("talk-2.assets"))
        val photo = Files.writeString(folder.resolve("photo.png"), "photo")
        Files.createSymbolicLink(folder.resolve("a full path.png"), photo)
        Files.createSymbolicLink(folder.resolve("z short path.png"), photo.fileName)
        changeIdOutside(deck, "talk-2") { withImage(it, "a full path.png") }
        val names = listOf("a full path.png", "photo.png", "z short path.png")
        assertEquals(names.associate { "assets/$it" to "photo" }, entriesInDocument())
        deck.crash()

        val again = openDeck()
        assertEquals(SyncState.Saved, again.sync.sync, "moving them is no edit")
        val assets = again.sync.deckFile.resolveSibling("talk.assets")
        for (name in names) assertEquals("photo", Files.readString(assets.resolve(name)), name)
        assertFalse(Files.exists(folder))
        again.editAndWait("Edited")
        again.waitForWriteBack()
        assertEquals(names.associate { "assets/$it" to "photo" }, entriesInDocument())
    }

    @Test
    fun `an image with an older deck id is found beside the folder of the deck file`() {
        writeDocument("Talk", "assets/a.png" to "a")
        val deck = openDeck()
        val folder = Files.createDirectory(deck.sync.deckFile.resolveSibling("talk-2.assets"))
        Files.writeString(folder.resolve("b.png"), "b")
        changeIdOutside(deck, "talk-2") { withImage(it, "b.png") }
        changeIdOutside(deck, "talk-3")
        assertEquals(mapOf("assets/a.png" to "a", "assets/b.png" to "b"), entriesInDocument())
    }

    @Test
    fun `gathering the images at the next open replaces none and keeps unsaved edits`() {
        writeDocument("Talk", "assets/a.png" to "mine")
        val deck = openDeck()
        deck.crash()
        val folder = Files.createDirectory(deck.sync.deckFile.resolveSibling("talk-2.assets"))
        Files.writeString(folder.resolve("A.png"), "other")
        Files.writeString(folder.resolve("new.png"), "new")

        val again = openDeck()
        val assets = again.sync.deckFile.resolveSibling("talk.assets")
        assertEquals("mine", Files.readString(assets.resolve("a.png")))
        assertEquals("other", Files.readString(folder.resolve("A.png")))
        assertEquals("new", Files.readString(assets.resolve("new.png")))
        assertEquals(SyncState.Dirty, again.sync.sync, "the document does not have the new image yet")
        again.waitForWriteBack()
        assertEquals(mapOf("assets/a.png" to "mine", "assets/new.png" to "new"), entriesInDocument())
    }

    @Test
    fun `a changed image with a hidden name is written back, but other hidden files are no edit`() {
        writeDocument("One")
        val deck = openDeck()
        val assets = Files.createDirectories(deck.sync.deckFile.resolveSibling("talk.assets"))
        val image = Files.writeString(assets.resolve(".photo.png"), "old")
        deck.store.edit("Background") { document ->
            document.copy(slides = document.slides.map { it.copy(background = Fill.Image(image = ImageFillSpec(".photo.png"))) })
        }
        waitUntil("the edit is noticed") { !deck.store.isDirty && deck.sync.sync != SyncState.Saved && storedState().notWrittenBack }
        deck.waitForWriteBack()

        Files.writeString(assets.resolve(".DS_Store"), "junk")
        Files.writeString(assets.resolve("._photo.png"), "junk")
        Files.writeString(assets.resolve(".photo.png.swp"), "junk")
        assertFalse(runBlocking { deck.sync.hasLocalEdits() }, "these files are no edit")

        Files.writeString(image, "changed")
        assertTrue(runBlocking { deck.sync.hasLocalEdits() }, "the image is an edit")
        waitUntil("the change is noticed") { deck.sync.sync == SyncState.Dirty }
        deck.waitForWriteBack()
        CiacolaDocumentReader.open(document).use { assertEquals("changed", it.readBytes("assets/.photo.png").decodeToString()) }
    }

    @Test
    fun `after a crash Studio goes on from its edits`() {
        writeDocument("Old")
        openDeck().run {
            editAndWait("Edited")
            crash()
        }
        assertEquals("Old", titleIn())

        val again = openDeck()
        assertEquals("Edited", again.title)
        again.waitForWriteBack()
        assertEquals("Edited", titleIn())
    }

    @Test
    fun `an edit that came just before the crash counts too`() {
        writeDocument("Old")
        val deckFile = openDeck().run { crash(); sync.deckFile }
        assertEquals(false, storedState().notWrittenBack)
        Files.writeString(deckFile, Files.readString(deckFile).replace("\"Old\"", "\"From an agent\""))

        val again = openDeck()
        assertEquals("From an agent", again.title)
        assertEquals(SyncState.Dirty, again.sync.sync)
    }

    @Test
    fun `after a crash a changed document is a conflict and Studio can keep its version`() {
        writeDocument("Old")
        openDeck().run {
            editAndWait("Mine")
            crash()
        }
        writeDocument("Theirs")

        val again = openDeck()
        assertEquals("Mine", again.title)
        assertIs<SyncState.Conflict>(again.sync.sync)
        now.addAndGet(QUIET_MS)
        assertIs<CloseFlushResult.HeldConflict>(runBlocking { again.sync.writeBackNow() })
        assertEquals("Theirs", titleIn(), "nothing is replaced before the user chooses")

        val copy = runBlocking { again.sync.keepMine() }.getOrThrow()
        assertEquals("Mine", titleIn())
        assertEquals("Theirs", titleIn(copy))
        assertEquals(SyncState.Saved, again.sync.sync)
    }

    @Test
    fun `a crash right after the document was replaced is no conflict`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("New")
        val before = storedState()
        deck.waitForWriteBack()
        val written = storedState().sha256
        deck.crash()
        // What is on disk when the app stops between the new document and the new state.
        Files.writeString(stateFile(), stateJson.encodeToString(WorkingCopyState.serializer(), before.copy(writingSha256 = written)))

        val again = openDeck()
        assertEquals("New", again.title)
        assertEquals(SyncState.Dirty, again.sync.sync)
    }

    @Test
    fun `a damaged state file never costs an edit`() {
        writeDocument("Old")
        openDeck().run {
            editAndWait("Mine")
            crash()
        }
        Files.writeString(stateFile(), "{")

        val again = openDeck()
        assertEquals("Mine", again.title)
        assertIs<SyncState.Conflict>(again.sync.sync)
    }

    @Test
    fun `an outside change without edits is loaded with its images`() {
        writeDocument("Old", "assets/gone.png" to "gone", "assets/kept.png" to "old")
        val deck = openDeck()
        writeDocument("From the sync service", "assets/kept.png" to "new")

        waitUntil("the new deck is shown") { deck.title == "From the sync service" && deck.sync.sync == SyncState.Saved }
        val assets = deck.sync.deckFile.resolveSibling("talk.assets")
        assertEquals("new", Files.readString(assets.resolve("kept.png")))
        assertTrue(Files.notExists(assets.resolve("gone.png")))
        assertEquals("From the sync service", titleIn())
        assertEquals(emptyList(), fullCopies())
    }

    /** Opens the document without the sync of the deck file, so that only this test changes something. */
    private fun openAlone(fileOps: AtomicFileOps, hasUnsavedEdits: () -> Boolean = { false }): CiacolaDocumentSync =
        assertIs<CiacolaDocumentOpening.Editable>(
            openCiacolaDocument(document, dataDir, recovery, hasUnsavedEdits, CiacolaDocumentSyncOptions(lockWaitMs = 0L, fileOps = fileOps)),
        ).sync

    @Test
    fun `an edit while the new document is unpacked keeps the images too`() {
        writeDocument("Old", "assets/a.png" to "mine")
        val isWatching = AtomicBoolean(false)
        val hasEdit = AtomicBoolean(false)
        val editsWhileUnpacking = object : AtomicFileOps by NativeAtomicFileOps {
            override fun moveToNewFile(from: Path, to: Path) {
                if (isWatching.get() && to.any { it.toString().startsWith("incoming-") }) hasEdit.set(true)
                NativeAtomicFileOps.moveToNewFile(from, to)
            }
        }
        openAlone(editsWhileUnpacking) { hasEdit.get() }.use { sync ->
            isWatching.set(true)
            writeDocument("Theirs", "assets/a.png" to "theirs")

            assertIs<SyncState.Conflict>(runBlocking { sync.checkNow() })
            assertTrue(hasEdit.get(), "the edit came while Studio unpacked the document")
            assertEquals("mine", Files.readString(sync.deckFile.resolveSibling("talk.assets").resolve("a.png")))
            assertTrue("\"Old\"" in Files.readString(sync.deckFile))
        }
    }

    /** Something writes the unpacked deck at the last moment, and Studio cannot make a recovery copy of it. */
    private fun changeDeckInTheLastMoment(exchange: (Path, Path) -> AtomicExchangeResult) {
        writeDocument("Old")
        val edit = AtomicBoolean(false)
        val sync = openAlone(object : AtomicFileOps by NativeAtomicFileOps {
            override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
                if (pathB.fileName.toString() == "talk.deck.json" && edit.getAndSet(false)) {
                    Files.writeString(pathB, Files.readString(pathB).replace("\"Old\"", "\"From an agent\""))
                }
                return exchange(pathA, pathB)
            }
        })
        // No folder can be made there.
        Files.writeString(recovery, "")
        sync.use {
            edit.set(true)
            writeDocument("Theirs")
            assertIs<SyncState.Conflict>(runBlocking { it.checkNow() })
            assertEquals(false, edit.get(), "the edit came in the last moment")
            assertTrue("From an agent" in Files.readString(it.deckFile), "the edit is still there")
        }

        val again = openDeck()
        assertEquals("From an agent", again.title, "and after a restart")
        assertIs<SyncState.Conflict>(again.sync.sync)
        assertEquals("Theirs", titleIn())
    }

    @Test
    fun `an edit in the last moment stays when its recovery copy fails`() {
        assumeExchangeWorks()
        changeDeckInTheLastMoment(NativeAtomicFileOps::exchange)
    }

    @Test
    fun `it also stays on a disk that cannot exchange files`() =
        changeDeckInTheLastMoment { _, _ -> AtomicExchangeResult.Unsupported("Not on this disk") }

    @Test
    fun `an outside change with edits waits for the user, who can take it`() {
        writeDocument("Old", "assets/a.png" to "mine")
        val deck = openDeck()
        deck.editAndWait("Mine")
        writeDocument("Theirs", "assets/a.png" to "theirs")
        waitUntil("the conflict is noticed") { deck.sync.sync is SyncState.Conflict }
        now.addAndGet(QUIET_MS)
        assertEquals("Mine", deck.title)
        assertEquals("Theirs", titleIn())

        val copy = runBlocking { deck.sync.takeTheirs() }.getOrThrow()
        waitUntil("the other version is shown") { deck.title == "Theirs" }
        assertEquals("Mine", titleIn(copy))
        assertEquals("mine", CiacolaDocumentReader.open(copy).use { it.readBytes("assets/a.png").decodeToString() }, "a full copy")
        assertEquals("theirs", Files.readString(deck.sync.deckFile.resolveSibling("talk.assets").resolve("a.png")))
        assertEquals("Theirs", titleIn())
    }

    @Test
    fun `a failed write holds the close and keeps the edits`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("Mine")
        diskIsFull.set(true)

        val held = assertIs<CloseFlushResult.HeldWriteFailed>(runBlocking { deck.sync.writeBackNow() })
        assertTrue("My talk.ciacola" in held.failure.message && "disk is full" in held.failure.message, held.failure.message)
        assertEquals("Old", titleIn())
        assertEquals("Mine", deck.title)
        assertEquals("Mine", titleIn(runBlocking { deck.sync.saveRecoveryCopy("close") }.getOrThrow()))

        diskIsFull.set(false)
        assertEquals(CloseFlushResult.Clean, runBlocking { deck.sync.writeBackNow() })
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `the same failure of every attempt is one line in the log`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("Mine")
        diskIsFull.set(true)
        val log = CiacolaLoggers.Deck as Logger
        val lines = ListAppender<ILoggingEvent>().apply { start() }
        log.addAppender(lines)
        try {
            waitUntil("Studio tries a few times") {
                now.addAndGet(QUIET_MS)
                failedExchanges.get() >= 3
            }
        } finally {
            log.detachAppender(lines)
        }
        val failures = lines.list.toList().map { it.formattedMessage }.filter { "Writing $document failed" in it }
        assertEquals(1, failures.size, failures.toString())
        assertTrue("IOException" in failures.single() && "Mine" !in failures.single(), failures.single())
    }

    /** The document is damaged outside, and the write of **Keep Studio Version** fails. The deck has no edits. */
    private fun failToKeepStudioVersionWithoutEdits(): OpenDeck {
        writeDocument("Mine")
        val deck = openDeck()
        Files.writeString(document, "damaged")
        waitUntil("the conflict is noticed") { deck.sync.sync is SyncState.Conflict }
        val folder = document.parent.toFile()
        try {
            assumeTrue("this user cannot lock a folder", folder.setWritable(false) && !Files.isWritable(document.parent))
            assertTrue(runBlocking { deck.sync.keepMine() }.isFailure)
        } finally {
            folder.setWritable(true)
        }
        val failure = assertIs<WriteFailure.BeforeExchange>(assertIs<SyncState.WriteFailed>(deck.sync.sync).failure)
        assertFalse(failure.waitsForChange)
        assertFalse(storedState().notWrittenBack, "no edit makes Studio write")
        assertEquals("damaged", Files.readString(document))
        return deck
    }

    @Test
    fun `a failed Keep Studio Version without edits is written by itself later`() {
        val deck = failToKeepStudioVersionWithoutEdits()
        deck.waitForWriteBack()
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `close writes the version that the user chose to keep`() {
        val deck = failToKeepStudioVersionWithoutEdits()
        assertEquals(CloseFlushResult.Clean, runBlocking { deck.sync.writeBackNow() })
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `another change after a failed Keep Studio Version is a new choice`() {
        val deck = failToKeepStudioVersionWithoutEdits()
        writeDocument("Newer")
        waitUntil("the new version is noticed") { deck.sync.sync is SyncState.Conflict }
        now.addAndGet(2 * QUIET_MS)
        assertIs<SyncState.Conflict>(runBlocking { deck.sync.checkNow() })
        assertEquals("Newer", titleIn())
        assertEquals("Mine", deck.title)
    }

    @Test
    fun `a failed Keep Studio Version with edits does not ask again`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("Mine")
        writeDocument("Theirs")
        waitUntil("the conflict is noticed") { deck.sync.sync is SyncState.Conflict }
        diskIsFull.set(true)
        assertTrue(runBlocking { deck.sync.keepMine() }.isFailure)
        assertIs<SyncState.WriteFailed>(runBlocking { deck.sync.checkNow() })
        assertEquals("Theirs", titleIn())

        diskIsFull.set(false)
        deck.waitForWriteBack()
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `a deleted document holds the close, and Save as New File writes a new one`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("Mine")
        Files.delete(document)

        val held = assertIs<CloseFlushResult.HeldWriteFailed>(runBlocking { deck.sync.writeBackNow() })
        assertIs<WriteFailure.FileMissing>(held.failure)
        assertTrue(Files.notExists(document))
        var created = false
        assertEquals(SyncState.Saved, runBlocking { deck.sync.retry { created = true } })
        assertTrue(created)
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `a second Studio opens the document read-only until the first one closes it`() {
        writeDocument("Talk")
        val first = openDeck()
        val second = assertIs<CiacolaDocumentOpening.ReadOnly>(opening())
        assertTrue("Another Studio has My talk.ciacola open" in second.reason, second.reason)
        assertEquals(document, documentOfWorkingFile(second.view.deckFile))
        assertTrue(second.view.deckFile.parent != first.sync.deckFile.parent)
        second.view.close()
        assertTrue(Files.notExists(second.view.deckFile))
        assertTrue(Files.exists(first.sync.deckFile))

        first.crash()
        assertIs<CiacolaDocumentOpening.Editable>(opening()).sync.close()
    }

    /** Without the fix, this fails only on Windows, which does not delete a read-only file. */
    @Test
    fun `a document that is marked read-only opens for viewing, and for editing without the mark`() {
        writeDocument("Talk")
        try {
            assertTrue(document.toFile().setReadOnly())
            assumeTrue("this user can write every file", !Files.isWritable(document))
            // The first time it is unpacked, and the second time the unpacked files are still there.
            repeat(2) {
                val viewing = assertIs<CiacolaDocumentOpening.ReadOnly>(opening())
                assertTrue("Studio may not write My talk.ciacola" in viewing.reason, viewing.reason)
                assertTrue("Talk" in Files.readString(viewing.view.deckFile))
                viewing.view.close()
                assertTrue(Files.notExists(viewing.view.deckFile))
            }
        } finally {
            document.toFile().setWritable(true)
        }
        val deck = openDeck()
        deck.editAndWait("Mine")
        deck.waitForWriteBack()
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `a document of a newer version is never written`() {
        writeDocument("Old")
        val deck = openDeck()
        deck.editAndWait("Mine")
        writeNewerDocument()
        val newer = Files.readAllBytes(document)
        waitUntil("the change is noticed") { deck.sync.sync is SyncState.Conflict }

        assertTrue("Update Ciacola" in runBlocking { deck.sync.keepMine() }.exceptionOrNull()?.message.orEmpty())
        assertTrue(runBlocking { deck.sync.takeTheirs() }.isFailure)
        assertContentEquals(newer, Files.readAllBytes(document))
        assertEquals("Mine", deck.title)
    }

    @Test
    fun `a document that cannot be opened says why`() {
        writeNewerDocument()
        val newer = Files.readAllBytes(document)
        val unusable = assertIs<CiacolaDocumentOpening.Unusable>(opening())
        assertTrue(unusable.isNewerVersion)
        val store = DeckDocumentStore()
        unusable.reportTo(store, document)
        assertTrue("My talk.ciacola" in assertIs<DeckLoadState.ReadOnlyNewerFormat>(store.load).message)
        assertContentEquals(newer, Files.readAllBytes(document))

        Files.writeString(document, "not a zip")
        assertEquals(false, assertIs<CiacolaDocumentOpening.Unusable>(opening()).isNewerVersion)
        Files.delete(document)
        assertTrue("does not exist" in assertIs<CiacolaDocumentOpening.Unusable>(opening()).message)
    }

    @Test
    fun `the writer replaces only the expected document`() {
        writeDocument("One")
        val expected = sha256OfFile(document)
        writeDocument("Two")
        val entry = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, "{}".toByteArray())
        fun write(sha256: String) =
            CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(entry), overwrite = true, expectedSha256 = sha256)

        val error = assertFailsWith<CiacolaDocumentException> { write(expected) }
        assertEquals(CiacolaDocumentException.Reason.ChangedOutside, error.reason)
        assertEquals("Two", titleIn())
        val written = write(sha256OfFile(document))
        assertEquals(sha256OfFile(document), written, "the result is the hash of the new file")
        assertEquals(1L, Files.list(document.parent).use { it.count() }, "no temporary file stays")
    }

    /** Replaces the document just before each of the first exchanges, so after every check of the writer. */
    private fun replacingBeforeExchange(vararg titles: String) = object : AtomicFileOps by NativeAtomicFileOps {
        private val next = titles.toMutableList()

        override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
            if (next.isNotEmpty()) writeDocument(next.removeAt(0))
            return NativeAtomicFileOps.exchange(pathA, pathB)
        }
    }

    private fun assumeExchangeWorks() =
        assumeTrue(NativeAtomicFileOps.probeExchangeSupport(document.parent) == AtomicExchangeResult.Success)

    private fun writeOver(fileOps: AtomicFileOps): String {
        val deck = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, "{}".toByteArray())
        return CiacolaDocumentWriter(fileOps = fileOps)
            .write(document, CiacolaDocumentManifest(), listOf(deck), overwrite = true, expectedSha256 = sha256OfFile(document))
    }

    @Test
    fun `a document that changes after the last check is not lost`() {
        assumeExchangeWorks()
        val changes = listOf(
            listOf("Theirs"),
            listOf("Theirs", "Theirs again"),
            // The other program goes back to a version that was there before.
            listOf("Theirs", "One"),
            listOf("Theirs", "Theirs again", "Theirs"),
        )
        for (titles in changes) {
            writeDocument("One")
            val error = assertFailsWith<CiacolaDocumentException> { writeOver(replacingBeforeExchange(*titles.toTypedArray())) }
            assertEquals(CiacolaDocumentException.Reason.ChangedOutside, error.reason)
            assertEquals(titles.last(), titleIn(), "the newest version of the other program stays")
            assertEquals(1L, Files.list(document.parent).use { it.count() }, "no temporary file stays")
        }
    }

    @Test
    fun `the version of another program is kept when it cannot go back`() {
        assumeExchangeWorks()
        writeDocument("One")
        val replacing = replacingBeforeExchange("Theirs")
        var exchanges = 0
        val error = assertFailsWith<IOException> {
            writeOver(object : AtomicFileOps by replacing {
                override fun exchange(pathA: Path, pathB: Path) =
                    if (exchanges++ == 0) replacing.exchange(pathA, pathB) else AtomicExchangeResult.Failed(5, "The disk is gone")
            })
        }
        val kept = Files.list(document.parent).use { all -> all.filter { it != document }.toList() }.single()
        assertEquals("Theirs", titleIn(kept))
        assertTrue(kept.toString() in error.message.orEmpty(), "the message says where it is")
    }

    @Test
    fun `a document that never stops changing keeps the version that came out last`() {
        assumeExchangeWorks()
        writeDocument("One")
        val titles = List(100) { "Theirs $it" }
        assertFailsWith<IOException> { writeOver(replacingBeforeExchange(*titles.toTypedArray())) }
        val kept = Files.list(document.parent).use { all -> all.filter { it != document }.toList() }.single()
        assertEquals(titles.indexOf(titleIn()) + 1, titles.indexOf(titleIn(kept)), "the file beside the document has the newest version")
    }

    @Test
    fun `a disk that cannot exchange files still gets the document`() {
        writeDocument("One")
        val written = writeOver(object : AtomicFileOps by NativeAtomicFileOps {
            override fun exchange(pathA: Path, pathB: Path) = AtomicExchangeResult.Unsupported("Not on this disk")
        })
        assertEquals(sha256OfFile(document), written)
        assertEquals(1L, Files.list(document.parent).use { it.count() }, "no temporary file stays")
    }

    @Test
    fun `a deck of a newer format opens for editing once the document has a known one`() {
        val newer = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, """{"format":99,"id":"talk"}""".toByteArray())
        CiacolaDocumentWriter().write(document, CiacolaDocumentManifest(), listOf(newer))
        val store = DeckDocumentStore()
        val sync = assertIs<CiacolaDocumentOpening.Editable>(opening(store)).sync
        val deck = OpenDeck(sync, store) { assertIs<DeckLoadState.ReadOnlyNewerFormat>(it) }

        writeDocument("Known")
        waitUntil("the deck loads") { store.load == DeckLoadState.Loaded }
        assertEquals("Known", deck.title)
        assertEquals(false, store.isReadOnly)
        deck.editAndWait("Edited")
        deck.waitForWriteBack()
        assertEquals("Edited", titleIn())
    }

    @Test
    fun `a long name with an emoji where it is cut still opens`() {
        val name = "a".repeat(59) + "\uD83D\uDE00 talk.ciacola"
        val target = try {
            document.resolveSibling(name)
        } catch (e: InvalidPathException) {
            throw AssumptionViolatedException("this system cannot have an emoji in a file name", e)
        }
        writeDocument("Talk")
        Files.move(document, target)

        val opened = openCiacolaDocument(target, dataDir, recovery, hasUnsavedEdits = { false }, options)
        assertIs<CiacolaDocumentOpening.Editable>(opened).sync.close()
    }

    @Test
    fun `only an unpacked deck file has a document`() {
        writeDocument("Talk")
        assertEquals(document, documentOfWorkingFile(openDeck().sync.deckFile))
        assertNull(documentOfWorkingFile(root.resolve("deck/talk.deck.json")))
        assertNull(documentOfWorkingFile(document))
    }

    /** A zip with a manifest of version 7. The writer refuses to make one. */
    private fun writeNewerDocument() {
        ZipOutputStream(Files.newOutputStream(document)).use { zip ->
            val files = listOf(
                CiacolaDocumentFormat.MIME_TYPE_ENTRY to CiacolaDocumentFormat.MIME_TYPE,
                CiacolaDocumentFormat.MANIFEST_ENTRY to """{"container":7,"deck":"deck.json"}""",
                CiacolaDocumentFormat.DECK_ENTRY to """{"id":"talk"}""",
            )
            for ((name, text) in files) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private companion object {
        const val QUIET_MS = 60_000L
    }
}
