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
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.review.ReviewCommentStatus
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.LeaveRest
import dev.sebastiano.ciacola.studio.RefusedNotesGuard
import dev.sebastiano.ciacola.studio.ReviewsAtLeave
import dev.sebastiano.ciacola.studio.StudioDeckSwitch
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The user chooses a deck after Close Deck, while Studio still writes a review comment. The commands, the switch,
 * the app host, the deck files, their locks and the review comments are the real ones. Only the disks are slow.
 */
@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class ChooseDeckWhileClosingTest {
    private val root: Path = Files.createTempDirectory("ciacola-choose-while-closing-").toRealPath()
    private val open = writeDeck("open")
    private val talk = writeDeck("talk")
    private val other = writeDeck("other")

    private val commentDisk = StalledDispatcher().apply { answers = true }
    private val reviews = ReviewCommentStore(
        storyboardDir = root.resolve("reviews"),
        workspaceRoot = root,
        envProvider = { null },
        systemPropertyProvider = { null },
        ioDispatcher = commentDisk,
        configFile = root.resolve("review-config.json"),
    )

    /** The disk that says which deck a file holds. */
    private val deckDisk = StalledDispatcher().apply { answers = true }
    private val requests = OpenFileRequests()
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val first = StudioLaunch(
        root, root.resolve(".storyboard"), root.resolve("recovery"), runBlocking { openSession(deckEntryToOpen(open)) }, mutableListOf(),
    )

    /** The ids of the decks that opened after [first]. */
    private val opened = CopyOnWriteArrayList<String>()
    private val host = StudioAppHost(
        initialLaunch = first,
        recentDecks = RecentDecks(RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME)), hostScope),
        scope = hostScope,
        io = deckDisk,
        openRequests = requests,
        openLaunch = { entry ->
            val session = openSession(entry)
            opened += entry.id
            StudioLaunch(root, root.resolve(".storyboard"), root.resolve("recovery"), session, mutableListOf())
        },
    )
    private val lints = mutableListOf<DocumentDeckLintController>()
    private lateinit var deckSwitch: StudioDeckSwitch
    private lateinit var commands: DeckFileCommands
    private var isWritingReviews by mutableStateOf(false)
    private var quits by mutableIntStateOf(0)

    /** Whether the comment was in its file each time that a deck closed. */
    private val commentSavedAtClose = mutableListOf<Boolean>()

    @AfterTest
    fun cleanUp() {
        commentDisk.answers = true
        commentDisk.runAll()
        reviews.close()
        lints.forEach { it.close() }
        host.close()
        // The recent decks can still be written, and that uses the folder.
        deckDisk.answers = true
        deckDisk.runAll()
        runBlocking { withTimeoutOrNull(10_000) { hostScope.coroutineContext.job.join() } }
        root.deleteRecursively()
    }

    private fun writeDeck(id: String): Path = Files.writeString(
        root.resolve("$id.deck.json"),
        CanonicalJson.print(DeckDocument(id = id, title = id, slides = listOf(SlideSpec(id = "s1")))),
    )

    private suspend fun openSession(entry: DeckEntry): ActiveDeckSession =
        preOpenDeckSession(entry, root.resolve("recovery"), loadToken = 0, decksDirProperty = null, dataDir = root.resolve("data"))

    /** The parts of the app that open and close decks. */
    @Composable
    private fun App() {
        val launch = host.launch
        if (launch == null) OpenRequestedFilesFromWelcome(host) else key(launch) { Studio(launch) }
    }

    @Composable
    private fun Studio(launch: StudioLaunch) {
        val session = launch.sessions.active
        val store = session.store
        val sync = rememberDocumentSyncController(store, session.fileSync, session.entry, session.documentCopy)
        val workspace = remember(sync) {
            StudioWorkspaceController(
                store = store,
                timelineController = DocumentTimelineController(store),
                elementController = DocumentElementInspectorController(store),
                themeController = DocumentThemeInspectorController(store),
                lintController = DocumentDeckLintController(store).also { lints += it },
                syncController = sync,
            )
        }
        val guard = remember(workspace) { RefusedNotesGuard(workspace) { null } }
        val scope = rememberCoroutineScope()
        deckSwitch = rememberStudioDeckSwitch(
            launch.sessions, workspace, guard, scope, host.deckLoads,
            openSession = { entry, _ -> openSession(entry) },
            openWithoutStudio = host::openDeck,
        ) {}
        commands = studioDeckFileCommands(
            host, workspace, scope, deckSwitch.choices, openFile = { open },
            openDeck = { deckSwitch.openDeck(it, fromFilePicker = true) },
            closeDeck = { deckSwitch.chooseToClose(SlowReviews(), ::closeDeck) },
        )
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

    private fun closeDeck() {
        commentSavedAtClose += Files.exists(reviews.commentsFile) && COMMENT_ID in Files.readString(reviews.commentsFile)
        host.closeDeck()
    }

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

    /** Sends a comment, and chooses Close Deck while its disk does not answer. */
    private fun ComposeUiTest.closeWithAnUnsavedComment() {
        runBlocking { reviews.awaitReady() }
        setContent { App() }
        waitForIdle()
        commentDisk.answers = false
        hostScope.launch { reviews.submitComment(comment(), dispatchImmediate = false, pngBytes = byteArrayOf(1)) }
        await { commentDisk.isWaiting }
        runOnIdle { commands.onCloseDeck() }
        await { isWritingReviews }
        assertSame(first, host.launch, "Studio waits for the comment")
    }

    private fun commentDiskAnswers() {
        commentDisk.answers = true
        commentDisk.runAll()
    }

    /** The deck [id] is open, and it opened once, after the comment was saved and the old deck was closed. */
    private fun ComposeUiTest.assertOpensOnce(id: String) {
        await { host.launch.let { it != null && it !== first } }
        pass()
        val session = assertNotNull(host.launch).sessions.active
        assertEquals(id, session.entry.id)
        assertFalse(session.store.isReadOnly, "the app did not lock itself out")
        assertEquals(listOf(id), opened.toList())
        assertEquals(listOf(true), commentSavedAtClose, "Studio closed once, with the comment in its file")
        assertNull(host.problem)
        assertNull(requests.pending)
        if (id == "open") return
        val closed = runBlocking { openSession(deckEntryToOpen(open)) }
        assertFalse(closed.store.isReadOnly, "the closed deck gave its lock back")
        closed.closeFiles()
    }

    private fun opensTalk(choose: () -> Unit) = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle(choose)
        pass()
        assertSame(first, host.launch, "the comment comes first")
        commentDiskAnswers()
        assertOpensOnce("talk")
    }

    private fun recent(file: Path) = RecentDeckItem(RecentDeck(file.toString(), title = file.fileName.toString()))

    @Test
    fun aDeckFromTheDeckListOpens() = opensTalk { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }

    @Test
    fun aRecentDeckOpens() = opensTalk { commands.onOpenRecent(recent(talk)) }

    @Test
    fun aFileFromOpenOpens() = opensTalk { commands.onOpenFile(talk) }

    @Test
    fun aFileFromTheSystemOpens() = opensTalk { requests.submit(listOf(talk)) }

    @Test
    fun aDeckShortcutOpensTheDeckThatTheListShows() = opensTalk {
        // The list is still read again when Studio goes away.
        deckSwitch.chooseDeckAt(1, shown = { listOf(deckEntryToOpen(open), deckEntryToOpen(talk)) }) { Job() }
    }

    @Test
    fun onlyTheLastDeckOpens() = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle { requests.submit(listOf(other)) }
        pass()
        runOnIdle {
            commands.onOpenRecent(recent(other))
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
        }
        commentDiskAnswers()
        assertOpensOnce("talk")
    }

    @Test
    fun theDeckThatClosesOpensAgainAndCanBeEdited() = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle { deckSwitch.chooseDeck(first.sessions.active.entry) }
        commentDiskAnswers()
        assertOpensOnce("open")
    }

    @Test
    fun aRecentDeckOnASlowDiskOpensAfterStudioIsGone() = runComposeUiTest {
        closeWithAnUnsavedComment()
        deckDisk.answers = false
        runOnIdle { commands.onOpenRecent(recent(talk)) }
        pass()
        commentDiskAnswers()
        await { host.launch == null }
        pass()
        deckDisk.answers = true
        deckDisk.runAll()
        assertOpensOnce("talk")
    }

    @Test
    fun aFileFromTheSystemThatIsStillReadDoesNotReplaceALaterChoice() = runComposeUiTest {
        closeWithAnUnsavedComment()
        deckDisk.answers = false
        runOnIdle { requests.submit(listOf(other)) }
        await { deckDisk.isWaiting }
        deckDisk.answers = true
        runOnIdle { commands.onOpenRecent(recent(talk)) }
        pass()
        deckDisk.runAll()
        pass()
        commentDiskAnswers()
        assertOpensOnce("talk")
    }

    /** The user calls [chooseOther], and then opens a file from the system that is still read when Studio closes. */
    private fun fileFromTheSystemReplaces(chooseOther: () -> Unit) = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle(chooseOther)
        pass()
        deckDisk.answers = false
        runOnIdle { requests.submit(listOf(talk)) }
        await { deckDisk.isWaiting }
        commentDiskAnswers()
        await { host.launch !== first }
        pass()
        deckDisk.answers = true
        deckDisk.runAll()
        assertOpensOnce("talk")
    }

    @Test
    fun aFileFromTheSystemThatIsStillReadReplacesAnEarlierFile() = fileFromTheSystemReplaces { commands.onOpenFile(other) }

    @Test
    fun aFileFromTheSystemThatIsStillReadReplacesAnEarlierDeck() =
        fileFromTheSystemReplaces { deckSwitch.chooseDeck(deckEntryToOpen(other)) }

    /** The file dialog can stay open for longer than Studio does. */
    @Test
    fun aFileChosenInADialogThatOutlivesStudioOpens() = runComposeUiTest {
        closeWithAnUnsavedComment()
        val commandsOfStudio = commands
        commentDiskAnswers()
        await { host.launch == null }
        waitForIdle()
        runOnIdle { commandsOfStudio.onOpenFile(talk) }
        assertOpensOnce("talk")
    }

    @Test
    fun closeDeckAgainKeepsTheWelcomeWindow() = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle {
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
            commands.onCloseDeck()
        }
        commentDiskAnswers()
        await { host.launch == null }
        pass()
        assertNull(host.launch)
        assertEquals(emptyList(), opened.toList())
        assertEquals(listOf(true), commentSavedAtClose)
    }

    @Test
    fun quitAfterTheChoiceOpensNothing() = runComposeUiTest {
        closeWithAnUnsavedComment()
        runOnIdle {
            deckSwitch.chooseDeck(deckEntryToOpen(talk))
            deckSwitch.chooseToLeave { quits++ }
        }
        commentDiskAnswers()
        await { quits == 1 }
        pass()
        assertEquals(1, quits)
        assertEquals(emptyList(), opened.toList())
        assertTrue(COMMENT_ID in Files.readString(reviews.commentsFile))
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
        const val COMMENT_ID = "rc-while-closing"
    }
}
