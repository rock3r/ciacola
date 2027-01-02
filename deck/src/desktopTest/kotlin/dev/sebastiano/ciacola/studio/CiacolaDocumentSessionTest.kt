package dev.sebastiano.ciacola.studio

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveInsightsIgnoreStore
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import dev.sebastiano.ciacola.document.CiacolaDocumentSyncOptions
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.CloseFlushResult
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.decodeDeckBytes
import dev.sebastiano.ciacola.inspector.insights.InsightsIgnoreUpdateResult
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentLintIssue
import dev.sebastiano.ciacola.inspector.lint.DocumentLintSource
import dev.sebastiano.ciacola.inspector.lint.LintSeverity
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.inspector.sync.RecoverySource
import dev.sebastiano.ciacola.opensActiveDeck
import dev.sebastiano.ciacola.welcome.StalledDispatcher
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue

/** Studio opens, edits and saves a `.ciacola` document, and always names the document. */
@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class CiacolaDocumentSessionTest {
    private val root: Path = Files.createTempDirectory("ciacola-document-session-").toRealPath()
    private val talks: Path = Files.createDirectories(root.resolve("talks"))
    private val dataDir: Path = root.resolve("data")
    private val document: Path = talks.resolve("My talk.ciacola")
    private val sessions = mutableListOf<ActiveDeckSession>()

    @AfterTest
    fun cleanUp() {
        talks.toFile().setWritable(true)
        sessions.forEach { it.closeFiles() }
        // A background save can still write its last file when a test ends.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (runCatching { root.deleteRecursively() }.isFailure && System.nanoTime() < deadline) Thread.sleep(50)
    }

    private fun writeDocument(title: String, file: Path = document, picture: String = "picture"): Path {
        val deck = DeckDocument(id = "talk", title = title, slides = listOf(SlideSpec(id = "slide-1", title = "One")))
        val entries = listOf(
            CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, CanonicalJson.print(deck).toByteArray()),
            CiacolaDocumentEntry.ofBytes("assets/a.png", picture.toByteArray()),
        )
        CiacolaDocumentWriter().write(file, CiacolaDocumentManifest(), entries, overwrite = true)
        return file
    }

    private fun titleIn(file: Path = document): String = CiacolaDocumentReader.open(file).use { reader ->
        assertIs<DeckDecodeResult.Success>(decodeDeckBytes(reader.readDeck())).document.title
    }

    private fun open(file: Path = document): ActiveDeckSession = runBlocking {
        val entry = assertNotNull(externalDeckEntryFor(file))
        preOpenDeckSession(entry, recoveryRootDir = root.resolve("recovery"), loadToken = 0, dataDir = dataDir)
    }.also { sessions += it }

    private fun controllerOf(session: ActiveDeckSession) =
        DocumentSyncController(session.store, assertNotNull(session.fileSync), documentCopy = session.documentCopy)

    private fun withController(session: ActiveDeckSession, block: suspend (DocumentSyncController) -> Unit) =
        controllerOf(session).use { controller -> runBlocking { block(controller) } }

    @Test
    fun `a document opens for editing and keeps its own place`() {
        writeDocument("Talk")
        val session = open()
        assertEquals(DeckLoadState.Loaded, session.store.load)
        assertFalse(session.store.isReadOnly)
        assertEquals("talk", session.entry.id)
        val source = assertIs<DeckSource.File>(session.source)
        assertEquals(document, source.place)
        assertTrue(source.file.startsWith(dataDir), "Studio edits the unpacked file")
        assertEquals("picture", Files.readString(assertNotNull(source.assetsDir).resolve("a.png")))
        assertEquals(document.toString(), sessionKeyFor(session.entry))
        withController(session) { assertEquals(document, it.deckFile) }
        assertTrue(opensActiveDeck(session.entry, session, fromFilePicker = true), "it must not open a second time")
    }

    @Test
    fun `an edit reaches the document while the deck stays open`() = runComposeUiTest {
        writeDocument("Old")
        val session = open()
        setContent { ActiveDeckFileSyncEffect(session.fileSync, session.documentSync) }
        waitForIdle()
        session.store.edit { it.copy(title = "New") }
        waitUntil(timeoutMillis = 30_000L) { titleIn() == "New" }
    }

    @Test
    fun `quit writes the document before the app exits`() {
        writeDocument("Old")
        val session = open()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        session.store.edit { it.copy(title = "New") }

        var titleAtExit: String? = null
        runBlocking { safeExit.saveThenExit(this, restart = false) { titleAtExit = titleIn() } }
        assertEquals("New", titleAtExit)
        assertNull(safeExit.saveFailure)
    }

    @Test
    fun `a document that cannot be written holds the quit and offers a full copy`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        writeDocument("Old")
        val session = open()
        val safeExit = StudioSafeExit(StudioDeckSessionHolder(session, closeSync = {}))
        session.store.edit { it.copy(title = "New") }
        talks.toFile().setWritable(false)
        assumeTrue("an administrator can write everywhere", !Files.isWritable(talks))

        var exits = 0
        runBlocking { safeExit.saveThenExit(this, restart = false) { exits++ } }
        assertEquals(0, exits)
        val reason = assertNotNull(safeExit.saveFailure)
        assertTrue("My talk.ciacola" in reason && dataDir.toString() !in reason, reason)
        assertEquals("Old", titleIn())
        assertEquals("New", session.store.document.title)

        runBlocking { safeExit.saveCopyThenExit(this) }
        assertEquals(1, exits)
        val copies = Files.walk(root.resolve("recovery")).use { all -> all.filter { it.toString().endsWith(".ciacola") }.toList() }
        assertEquals(listOf("New"), copies.map(::titleIn))

        talks.toFile().setWritable(true)
        session.closeFiles()
        assertEquals("New", open().store.document.title, "the edits are still there at the next open")
    }

    @Test
    fun `a deck switch writes the document and releases it`() {
        writeDocument("Old")
        val other = open(writeDocument("Other", talks.resolve("Other.ciacola")))
        val session = open()
        val holder = StudioDeckSessionHolder(session)
        withController(session) { controller ->
            val revision = session.store.revision
            session.store.edit { it.copy(title = "New") }
            assertTrue(flushOutgoingBeforeSwap(controller, revision, dirtyAtSwitchStart = false))
        }
        assertEquals("New", titleIn())
        holder.switchTo(other)
        val again = open()
        assertFalse(again.store.isReadOnly, "the switch gave the lock back")
        assertEquals("New", again.store.document.title)
    }

    @Test
    fun `an edit while a deck switch looks at the document is saved`() {
        writeDocument("Old")
        val disk = StalledDispatcher().apply { answers = true }
        val session = runBlocking {
            openDocumentSession(
                assertNotNull(externalDeckEntryFor(document)), document, dataDir, root.resolve("recovery"), loadToken = 0,
                options = CiacolaDocumentSyncOptions(dispatcher = disk),
            )
        }.also { sessions += it }
        withController(session) { controller ->
            coroutineScope {
                disk.answers = false
                val maySwitch = async { flushOutgoingBeforeSwap(controller, session.store.revision, dirtyAtSwitchStart = false) }
                withTimeout(30_000) { while (!disk.isWaiting) delay(10) }
                session.store.edit { it.copy(title = "New") }
                disk.answers = true
                disk.runAll()
                assertTrue(maySwitch.await())
            }
        }
        assertEquals("New", titleIn())
    }

    @Test
    fun `a deck switch also writes a changed image`() {
        writeDocument("Talk")
        val session = open()
        val source = assertIs<DeckSource.File>(session.source)
        Files.writeString(assertNotNull(source.assetsDir).resolve("a.png"), "new picture")
        withController(session) { assertTrue(flushOutgoingBeforeSwap(it, session.store.revision, dirtyAtSwitchStart = false)) }
        assertEquals("new picture", CiacolaDocumentReader.open(document).use { it.readBytes("assets/a.png").decodeToString() })
    }

    @Test
    fun `an imported image with a hidden name is still there on another computer`() {
        writeDocument("Talk")
        val picture = root.resolve("pictures/.photo.png")
        Files.createDirectories(picture.parent)
        ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", picture.toFile())

        val session = open()
        val source = assertIs<DeckSource.File>(session.source)
        val assets = assertNotNull(source.assetsDir)
        val imported = importImageAssetWithResult(picture, deckId = "talk", deckDir = source.file.parent, assetsDir = assets)
        val src = assertNotNull(imported.relativeSrc, imported.errorMessage)
        Files.writeString(assets.resolve(".DS_Store"), "junk")
        save(session) { deck ->
            deck.copy(slides = deck.slides.map { it.copy(background = Fill.Image(image = ImageFillSpec(src))) })
        }
        session.closeFiles()
        CiacolaDocumentReader.open(document).use {
            assertEquals(setOf("deck.json", "assets/a.png", "assets/$src"), it.entryNames.toSet())
        }

        // Another computer has no unpacked files yet.
        dataDir.deleteRecursively()
        val again = open()
        val unpacked = assertNotNull(assertIs<DeckSource.File>(again.source).assetsDir).resolve(src)
        assertContentEquals(Files.readAllBytes(picture), Files.readAllBytes(unpacked))
        assertEquals(SyncState.Saved, runBlocking { assertNotNull(again.documentSync).checkNow() }, "opening it is no edit")

        save(again) { it.copy(title = "New") }
        assertEquals("New", titleIn())
        CiacolaDocumentReader.open(document).use {
            assertContentEquals(Files.readAllBytes(picture), it.readBytes("assets/$src"))
        }
    }

    /** Edits the deck, and writes the document as a deck switch does. */
    private fun save(session: ActiveDeckSession, edit: (DeckDocument) -> DeckDocument) = withController(session) { controller ->
        val revision = session.store.revision
        assertTrue(session.store.edit("Edit", transform = edit))
        assertTrue(flushOutgoingBeforeSwap(controller, revision, dirtyAtSwitchStart = false))
    }

    @Test
    fun `a document that changes during a drag replaces no image`() {
        writeDocument("Old", picture = "mine")
        val session = open()
        val sync = assertNotNull(session.documentSync)
        val picture = assertNotNull(assertIs<DeckSource.File>(session.source).assetsDir).resolve("a.png")
        val drag = assertNotNull(session.store.begin("Move"))
        drag.update { it.copy(title = "Mine") }
        writeDocument("Theirs", picture = "theirs")

        assertIs<SyncState.Conflict>(runBlocking { sync.checkNow() })
        assertEquals("mine", Files.readString(picture))
        drag.commit()
        withController(session) { assertEquals(SyncState.Saved, it.keepMine()) }
        CiacolaDocumentReader.open(document).use { assertEquals("mine", it.readBytes("assets/a.png").decodeToString()) }
        assertEquals("Mine", titleIn())
    }

    @Test
    fun `a cancelled drag lets the changed document load`() = runComposeUiTest {
        writeDocument("Old", picture = "mine")
        val session = open()
        val sync = assertNotNull(session.documentSync)
        val picture = assertNotNull(assertIs<DeckSource.File>(session.source).assetsDir).resolve("a.png")
        setContent { ActiveDeckFileSyncEffect(session.fileSync, sync) }
        val drag = assertNotNull(session.store.begin("Move"))
        drag.update { it.copy(title = "Mine") }
        writeDocument("Theirs", picture = "theirs")
        waitUntil(timeoutMillis = 30_000L) { sync.sync is SyncState.Conflict }
        assertEquals("mine", Files.readString(picture))

        drag.cancel()
        waitUntil(timeoutMillis = 30_000L) { session.store.document.title == "Theirs" && sync.sync == SyncState.Saved }
        assertEquals("theirs", Files.readString(picture))
        assertEquals("Theirs", titleIn())
    }

    @Test
    fun `a changed document holds the close until the user keeps the Studio version`() {
        writeDocument("Old")
        val session = open()
        withController(session) { controller ->
            session.store.edit { it.copy(title = "Mine") }
            writeDocument("Theirs")
            var closed = false
            assertIs<CloseFlushResult.HeldConflict>(controller.requestClose(onAllowClose = { closed = true }))
            assertFalse(closed)
            assertIs<SyncState.Conflict>(controller.syncState)
            assertEquals(StudioSaveState.Conflict, studioSaveStateFor(session.store, controller.syncState))
            assertTrue(controller.shouldShowStickyBanner)

            assertEquals(SyncState.Saved, controller.keepMine())
            assertEquals("Mine", titleIn())
            val notice = controller.statusMessage.orEmpty()
            assertTrue("Saved the other version to" in notice && dataDir.toString() !in notice, notice)
            assertEquals(CloseFlushResult.Clean, controller.requestClose(onAllowClose = { closed = true }))
            assertTrue(closed)
        }
    }

    @Test
    fun `the recovery list shows no file of Studio's unpacked deck`() {
        writeDocument("Old")
        val session = open()
        save(session) { it.copy(title = "New") }
        withController(session) { controller ->
            val older = controller.refreshRecoveryEntries().single()
            assertEquals("Older version", older.label)
            assertEquals(RecoverySource.WorkingCopy, older.source)
            assertNull(older.shownPath)
        }
    }

    @Test
    fun `the user can take the changed document instead`() {
        writeDocument("Old")
        val session = open()
        withController(session) { controller ->
            session.store.edit { it.copy(title = "Mine") }
            writeDocument("Theirs")
            controller.requestClose(onAllowClose = {})
            val copy = controller.takeTheirs().getOrThrow()
            assertEquals("Theirs", session.store.document.title)
            assertEquals("Theirs", titleIn())
            assertEquals("Mine", titleIn(copy))
            assertEquals(SyncState.Saved, controller.syncState)
        }
    }

    @Test
    fun `a second Studio shows the document read-only and says why`() {
        writeDocument("Talk")
        open()
        val second = open()
        assertTrue(second.store.isReadOnly)
        assertEquals("Talk", second.store.document.title)
        assertFalse(second.store.edit { it.copy(title = "No") })
        withController(second) { controller ->
            val reason = assertIs<SyncState.ReadOnly>(controller.syncState).reason
            assertTrue("Another Studio has My talk.ciacola open" in reason, reason)
            assertEquals(CloseFlushResult.Clean, controller.requestClose(onAllowClose = {}))
        }
        assertFalse(opensActiveDeck(second.entry, second, fromFilePicker = true), "the user can try it again")
    }

    private fun insight(code: String) = DocumentLintIssue(
        id = code,
        code = code,
        severity = LintSeverity.Insight,
        source = DocumentLintSource.StructuralInsight,
        slideIndex = 0,
        slideId = "slide-1",
        title = code,
        detail = code,
    )

    private fun withIssues(session: ActiveDeckSession, block: (DocumentDeckLintController) -> Unit) =
        DocumentDeckLintController(
            store = session.store,
            ignoreStore = session.source.resolveInsightsIgnoreStore(),
            ownerContext = Dispatchers.Default,
        ).use(block)

    @Test
    fun `an insight is not hidden in a document that is only viewed`() {
        writeDocument("Talk")
        val first = open()
        withIssues(first) { assertIs<InsightsIgnoreUpdateResult.Updated>(it.hideInsight(insight("EMOJI"))) }
        withController(first) { assertTrue(flushOutgoingBeforeSwap(it, first.store.revision, dirtyAtSwitchStart = false)) }

        val second = open()
        assertTrue(second.store.isReadOnly)
        withIssues(second) { issues ->
            issues.reloadHideRules()
            assertTrue(issues.isHidden(insight("EMOJI")), "what the document hides stays hidden")
            // The copy that Studio shows is deleted on close, so the choice would be lost without a word.
            assertIs<InsightsIgnoreUpdateResult.ReadOnly>(issues.hideInsight(insight("SPAM")))
            assertFalse(issues.isHidden(insight("SPAM")))
            assertFalse(issues.unhideInsight(insight("EMOJI")))
            assertTrue(issues.isHidden(insight("EMOJI")))
        }
    }

    @Test
    fun `a document of a newer version is shown as such and not changed`() {
        ZipOutputStream(Files.newOutputStream(document)).use { zip ->
            for ((name, text) in listOf("manifest.json" to """{"container":7,"deck":"deck.json"}""", "deck.json" to """{"id":"talk"}""")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        val before = Files.readAllBytes(document)
        val session = open()
        val load = assertIs<DeckLoadState.ReadOnlyNewerFormat>(session.store.load)
        assertTrue("Update Ciacola" in load.message, load.message)
        assertNull(session.fileSync)
        assertEquals(document, assertIs<DeckSource.File>(session.source).place)
        assertEquals(CloseFlushResult.Clean, runBlocking { session.saveForClose() })
        assertContentEquals(before, Files.readAllBytes(document))
    }

    @Test
    fun `Open takes both kinds of deck file and nothing else`() {
        writeDocument("Talk")
        assertEquals(document.toString(), externalDeckEntryFor(document)?.externalFilePath)
        assertNotNull(externalDeckEntryFor(talks.resolve("loose.deck.json")))
        assertEquals("loose", externalDeckEntryFor(talks.resolve("loose.DECK.JSON"))?.id)
        assertNull(externalDeckEntryFor(talks.resolve("notes.json")))
        assertNull(externalDeckEntryFor(talks.resolve(".ciacola")))
    }

    @Test
    fun `the review folder belongs to the document`() {
        writeDocument("Talk")
        val storage = root.resolve("workspace/storyboard")
        fun folderOf(file: Path) = reviewDirForDeckFile(storage, "talk", file, listedDeck = { null })
        val unpacked = assertIs<DeckSource.File>(open().source).file

        val folder = folderOf(unpacked)
        assertEquals(folder, folderOf(document))
        val owner = Files.readString(folder.resolve(REVIEW_OWNER_FILE_NAME))
        assertTrue("My talk.ciacola" in owner && "deck.json" !in owner, owner)

        val copy = Files.copy(document, talks.resolve("My talk copy.ciacola"))
        assertTrue(folderOf(copy) != folder, "a copy has its own comments")
    }
}
