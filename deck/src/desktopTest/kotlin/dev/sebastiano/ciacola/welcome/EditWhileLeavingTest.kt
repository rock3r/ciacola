package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.CiacolaDocumentEntry
import dev.sebastiano.ciacola.document.CiacolaDocumentFormat
import dev.sebastiano.ciacola.document.CiacolaDocumentManifest
import dev.sebastiano.ciacola.document.CiacolaDocumentReader
import dev.sebastiano.ciacola.document.CiacolaDocumentSyncOptions
import dev.sebastiano.ciacola.document.CiacolaDocumentWriter
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.decodeDeckBytes
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.DocumentSyncController
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.studio.ActiveDeckFileSyncEffect
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.LeaveRest
import dev.sebastiano.ciacola.studio.RefusedNotesGuard
import dev.sebastiano.ciacola.studio.ReviewsAtLeave
import dev.sebastiano.ciacola.studio.StudioDeckSwitch
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.openDocumentSession
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.studio.rememberDocumentSyncController
import dev.sebastiano.ciacola.studio.rememberStudioDeckSwitch
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * The user edits the deck after Close Deck or Quit, while Studio still writes a review comment. The switch, the app
 * host, the deck files, their locks, the background save and the review comments are the real ones. Only the disks
 * are slow.
 */
@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class EditWhileLeavingTest {
    private val root: Path = Files.createTempDirectory("ciacola-edit-while-leaving-").toRealPath()
    private val talk = writeDeck("talk")
    private val open = writeDeck("open")

    private val commentDisk = StalledDispatcher().apply { answers = true }
    private val reviews = ReviewCommentStore(
        storyboardDir = root.resolve("reviews"),
        workspaceRoot = root,
        envProvider = { null },
        systemPropertyProvider = { null },
        ioDispatcher = commentDisk,
        configFile = root.resolve("review-config.json"),
    )

    /** The disk of the open deck, in the tests that make it slow. */
    private val deckDisk = StalledDispatcher().apply { answers = true }
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    /** The ids of the decks that opened after the first one. */
    private val opened = CopyOnWriteArrayList<String>()
    private val lints = mutableListOf<DocumentDeckLintController>()
    private lateinit var first: StudioLaunch
    private lateinit var host: StudioAppHost
    private lateinit var workspace: StudioWorkspaceController
    private lateinit var guard: RefusedNotesGuard
    private lateinit var deckSwitch: StudioDeckSwitch
    private lateinit var uiScope: CoroutineScope
    private var isWritingReviews by mutableStateOf(false)
    private var closes by mutableIntStateOf(0)
    private var quits by mutableIntStateOf(0)
    private var titleAtQuit: String? = null

    @AfterTest
    fun cleanUp() {
        for (disk in listOf(commentDisk, deckDisk)) {
            disk.answers = true
            disk.runAll()
        }
        reviews.close()
        lints.forEach { it.close() }
        if (::host.isInitialized) host.close()
        // A background save can still write its last file when a test ends.
        val deadline = System.nanoTime() + 10_000_000_000L
        while (runCatching { root.deleteRecursively() }.isFailure && System.nanoTime() < deadline) Thread.sleep(50)
    }

    private fun json(id: String, title: String) =
        CanonicalJson.print(DeckDocument(id = id, title = title, slides = listOf(SlideSpec(id = "s1"))))

    private fun writeDeck(id: String): Path = Files.writeString(root.resolve("$id.deck.json"), json(id, title = "Old"))

    private fun writeDocument(title: String = "Old"): Path {
        val file = root.resolve("My talk.ciacola")
        val deck = CiacolaDocumentEntry.ofBytes(CiacolaDocumentFormat.DECK_ENTRY, json("document", title = title).toByteArray())
        CiacolaDocumentWriter().write(file, CiacolaDocumentManifest(), listOf(deck), overwrite = true)
        return file
    }

    private fun titleIn(file: Path): String {
        val isDocument = file.toString().endsWith(CiacolaDocumentFormat.EXTENSION)
        val bytes = if (isDocument) CiacolaDocumentReader.open(file).use { it.readDeck() } else Files.readAllBytes(file)
        return assertIs<DeckDecodeResult.Success>(decodeDeckBytes(bytes)).document.title
    }

    private suspend fun openSession(entry: DeckEntry): ActiveDeckSession =
        preOpenDeckSession(entry, root.resolve("recovery"), loadToken = 0, decksDirProperty = null, dataDir = root.resolve("data"))

    private fun launchOf(session: ActiveDeckSession) =
        StudioLaunch(root, root.resolve(".storyboard"), root.resolve("recovery"), session, mutableListOf())

    /** Shows Studio with the deck of [session]. */
    private fun ComposeUiTest.startStudio(session: ActiveDeckSession) {
        first = launchOf(session)
        host = StudioAppHost(
            initialLaunch = first,
            recentDecks = RecentDecks(RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME)), hostScope),
            scope = hostScope,
            openLaunch = { entry -> launchOf(openSession(entry)).also { opened += entry.id } },
        )
        runBlocking { reviews.awaitReady() }
        setContent { host.launch?.let { launch -> key(launch) { Studio(launch) } } }
        waitForIdle()
    }

    @Composable
    private fun Studio(launch: StudioLaunch) {
        val session = launch.sessions.active
        val store = session.store
        ActiveDeckFileSyncEffect(session.fileSync, session.documentSync)
        val sync = rememberDocumentSyncController(store, session.fileSync, session.entry, session.documentCopy)
        workspace = remember(sync) {
            StudioWorkspaceController(
                store = store,
                timelineController = DocumentTimelineController(store),
                elementController = DocumentElementInspectorController(store),
                themeController = DocumentThemeInspectorController(store),
                lintController = DocumentDeckLintController(store).also { lints += it },
                syncController = sync,
            )
        }
        guard = remember(workspace) { RefusedNotesGuard(workspace) { null } }
        uiScope = rememberCoroutineScope()
        deckSwitch = rememberStudioDeckSwitch(
            launch.sessions, workspace, guard, uiScope, host.deckLoads,
            openSession = { entry, _ -> openSession(entry) },
            openWithoutStudio = host::openDeck,
        ) {}
    }

    /** What the app writes, with a longer limit: the clock of the test runs faster than the disk. */
    private inner class SlowReviews : LeaveRest {
        private val real = ReviewsAtLeave(reviews, timeoutMs = 600_000L)

        override suspend fun write() {
            isWritingReviews = true
            real.write()
        }

        override suspend fun giveUp() = real.giveUp()
    }

    private fun closeDeck() = deckSwitch.chooseToClose(SlowReviews()) {
        closes++
        host.closeDeck()
    }

    private fun quit(file: Path = open) = deckSwitch.chooseToLeave(SlowReviews()) {
        titleAtQuit = titleIn(file)
        quits++
    }

    private val store: DeckDocumentStore get() = first.sessions.active.store
    private val sync: DocumentSyncController get() = assertNotNull(workspace.syncController)

    private fun edit(title: String) = assertTrue(store.edit { it.copy(title = title) })

    private fun ComposeUiTest.await(condition: () -> Boolean) = waitUntil(timeoutMillis = 30_000) {
        Snapshot.sendApplyNotifications()
        condition()
    }

    /** Gives the app time to do something that it should not do. */
    private fun ComposeUiTest.pass() = repeat(20) {
        Snapshot.sendApplyNotifications()
        waitForIdle()
        Thread.sleep(25)
    }

    /** Sends a comment, and calls [leave] while its disk does not answer. The deck is saved when this returns. */
    private fun ComposeUiTest.leaveWithAnUnsavedComment(
        session: ActiveDeckSession = runBlocking { openSession(deckEntryToOpen(open)) },
        leave: () -> Unit,
    ) {
        startStudio(session)
        commentDisk.answers = false
        hostScope.launch { reviews.submitComment(comment(), dispatchImmediate = false, pngBytes = byteArrayOf(1)) }
        await { commentDisk.isWaiting }
        runOnIdle(leave)
        await { isWritingReviews }
        assertSame(first, host.launch, "Studio waits for the comment")
    }

    private fun commentDiskAnswers() {
        commentDisk.answers = true
        commentDisk.runAll()
    }

    private fun isCommentInFile() = Files.exists(reviews.commentsFile) && COMMENT_ID in Files.readString(reviews.commentsFile)

    private fun ComposeUiTest.assertClosedWith(title: String, file: Path) {
        await { host.launch == null }
        pass()
        assertEquals(1, closes)
        assertEquals(title, titleIn(file))
        assertTrue(isCommentInFile())
        val again = runBlocking { openSession(deckEntryToOpen(file)) }
        assertFalse(again.store.isReadOnly, "the closed deck gave its lock back")
        assertEquals(title, again.store.document.title)
        again.closeFiles()
    }

    /** The user stays. The fields take text, the deck takes edits, and the review store still works. */
    private fun ComposeUiTest.assertStudioGoesOn() {
        assertSame(first, host.launch)
        assertEquals(0, closes + quits)
        assertFalse(deckSwitch.isLeavingDeck(), "the fields take text")
        assertTrue(isCommentInFile())
        // A closed store drops this.
        reviews.deleteComment(COMMENT_ID)
        await { !isCommentInFile() }
        runOnIdle { edit("After") }
    }

    @Test
    fun anEditAfterCloseDeckIsSaved() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        runOnIdle { edit("Edited") }
        commentDiskAnswers()
        assertClosedWith("Edited", open)
    }

    @Test
    fun textTypedAfterCloseDeckIsSaved() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        // A field holds its text until it loses the focus.
        val unregister = workspace.pendingTextEdits.register(flush = { store.edit { it.copy(title = "Typed") } })
        commentDiskAnswers()
        assertClosedWith("Typed", open)
        unregister()
    }

    @Test
    fun anEditAfterCloseDeckReachesTheDocument() = runComposeUiTest {
        val document = writeDocument()
        leaveWithAnUnsavedComment(runBlocking { openSession(deckEntryToOpen(document)) }, leave = ::closeDeck)
        runOnIdle { edit("Edited") }
        commentDiskAnswers()
        assertClosedWith("Edited", document)
    }

    @Test
    fun anEditAfterQuitIsSaved() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::quit)
        runOnIdle { edit("Edited") }
        commentDiskAnswers()
        await { quits == 1 }
        assertEquals("Edited", titleAtQuit)
        assertTrue(isCommentInFile())
    }

    @Test
    fun anEditAfterQuitWhileTheDeckClosesIsSaved() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        runOnIdle { quit() }
        runOnIdle { edit("Edited") }
        commentDiskAnswers()
        await { quits == 1 }
        pass()
        assertEquals("Edited", titleAtQuit)
        assertEquals(1, quits)
        assertEquals(0, closes)
    }

    @Test
    fun anEditBeforeTheChosenDeckOpensIsSaved() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        runOnIdle {
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
            edit("Edited")
        }
        commentDiskAnswers()
        await { opened.toList() == listOf("talk") }
        assertEquals("Edited", titleIn(open))
        assertEquals(1, closes)
    }

    /** The document takes long to write, and the user edits the deck again in that time. */
    @Test
    fun anEditDuringTheSaveItselfIsSaved() = runComposeUiTest {
        val document = writeDocument()
        val session = runBlocking {
            openDocumentSession(
                deckEntryToOpen(document), document, root.resolve("data"), root.resolve("recovery"), loadToken = 0,
                options = CiacolaDocumentSyncOptions(dispatcher = deckDisk),
            )
        }
        val unpacked = assertIs<DeckSource.File>(session.source).file
        startStudio(session)
        runOnIdle {
            deckDisk.answers = false
            edit("First")
            quit(document)
        }
        await { titleIn(unpacked) == "First" && !store.isDirty && deckDisk.isWaiting }
        runOnIdle { edit("Second") }
        deckDisk.answers = true
        deckDisk.runAll()
        await { quits == 1 }
        assertEquals("Second", titleAtQuit)
    }

    /** Edits the deck while it closes, and so does another program. Studio must ask. */
    private fun ComposeUiTest.closeWithAConflict(alsoChoose: () -> Unit = {}) {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        runOnIdle {
            alsoChoose()
            edit("Mine")
            Files.writeString(open, json("open", title = "Theirs"))
        }
        commentDiskAnswers()
        await { sync.closeGuard is CloseGuardState.Confirming }
        pass()
        assertSame(first, host.launch, "Studio waits for the answer")
        assertEquals(0, closes)
    }

    @Test
    fun theUserCanStayWhenTheNewEditCannotBeSaved() = runComposeUiTest {
        closeWithAConflict()
        runOnIdle { sync.cancelCloseGuard() }
        pass()
        assertStudioGoesOn()

        // The close that the user stopped does not come back, and other decks open as usual.
        uiScope.launch { sync.keepMine() }
        await { store.sync == SyncState.Saved }
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        await { first.sessions.active.entry.id == "talk" }
        assertEquals("After", titleIn(open))
        assertSame(first, host.launch)
        assertEquals(0, closes)
    }

    @Test
    fun aRecoveryCopyFinishesTheCloseAndStudioAsksOnce() = runComposeUiTest {
        closeWithAConflict(alsoChoose = { deckSwitch.chooseDeck(deckEntryToOpen(talk)) })
        val controller = sync
        uiScope.launch { controller.saveRecoveryCopyAndClose(deckSwitch::finishHeldLeave) }
        await { opened.toList() == listOf("talk") }
        assertEquals(1, closes)
        assertIs<CloseGuardState.Idle>(controller.closeGuard)
        assertEquals("Theirs", titleIn(open))
        val copies = Files.walk(root.resolve("recovery")).use { all -> all.filter { Files.isRegularFile(it) }.toList() }
        assertTrue(copies.any { "\"Mine\"" in Files.readString(it) }, "the edit is in the copy")
    }

    /** Another program changed the document too. The user saves a copy of the own version and goes to another deck. */
    @Test
    fun aRecoveryCopyOfADocumentFinishesTheSwitchAndStudioAsksOnce() = runComposeUiTest {
        val document = writeDocument()
        startStudio(runBlocking { openSession(deckEntryToOpen(document)) })
        val controller = sync
        runOnIdle {
            edit("Mine")
            writeDocument("Theirs")
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
        }
        await { controller.closeGuard is CloseGuardState.Confirming }
        uiScope.launch { controller.saveRecoveryCopyAndClose(deckSwitch::finishHeldLeave) }
        await { first.sessions.active.entry.id == "talk" }
        assertIs<CloseGuardState.Idle>(controller.closeGuard)
        assertEquals("Theirs", titleIn(document))
        val copies = Files.walk(root.resolve("recovery")).use { all -> all.filter { it.toString().endsWith(CiacolaDocumentFormat.EXTENSION) }.toList() }
        assertEquals(listOf("Mine"), copies.map(::titleIn))
    }

    @Test
    fun notesThatTheDeckRefusesAreAskedAboutAndTheUserCanStay() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::closeDeck)
        val unregister = workspace.pendingTextEdits.register(flush = {}, refusedText = { "Notes" })
        commentDiskAnswers()
        await { guard.isAsking }
        pass()
        assertEquals(0, closes)
        runOnIdle { guard.stay() }
        pass()
        assertStudioGoesOn()

        runOnIdle(::closeDeck)
        await { guard.isAsking }
        runOnIdle { guard.leaveWithoutNotes() }
        await { host.launch == null }
        assertEquals(1, closes, "Studio asks once for each close")
        assertEquals("After", titleIn(open))
        unregister()
    }

    @Test
    fun aDeckChosenAfterQuitDoesNotStopIt() = runComposeUiTest {
        leaveWithAnUnsavedComment(leave = ::quit)
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        pass()
        commentDiskAnswers()
        await { quits == 1 }
        pass()
        assertEquals(1, quits)
        assertEquals("open", first.sessions.active.entry.id)
        assertEquals(emptyList(), opened.toList())
    }

    /** The deck is saved already, so its disk must not hold the close any more. */
    @Test
    fun anUnchangedDeckOnADiskThatStoppedAnsweringCloses() = runComposeUiTest {
        val deckStore = DeckDocumentStore()
        val fileSync = DeckFileSync(open, root.resolve("recovery"), deckStore, ioDispatcher = deckDisk)
        assertEquals(DeckLoadState.Loaded, runBlocking { fileSync.open() })
        val source = DeckSource.File(open, assetsDir = null)
        leaveWithAnUnsavedComment(
            ActiveDeckSession(deckEntryToOpen(open), source, deckStore, fileSync, loadToken = 0),
            leave = ::closeDeck,
        )
        deckDisk.answers = false
        commentDiskAnswers()
        await { host.launch == null }
        assertEquals(1, closes)
        assertNull(host.problem)
    }

    private fun comment() = SlideReviewComment(
        id = COMMENT_ID,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        stageX = 1f,
        stageY = 1f,
        target = ReviewTargetHit(kind = "Text", label = "Title"),
        note = "A note",
        status = ReviewCommentStatus.Queued,
        createdAt = "2026-01-01T00:00:00Z",
    )

    private companion object {
        const val COMMENT_ID = "rc-while-leaving"
    }
}
