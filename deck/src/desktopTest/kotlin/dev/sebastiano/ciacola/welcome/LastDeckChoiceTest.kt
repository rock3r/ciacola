package dev.sebastiano.ciacola.welcome

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.sebastiano.ciacola.DeckCatalogRefreshCoordinator
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.StudioLaunch
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFileSync
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.sync.CloseGuardState
import dev.sebastiano.ciacola.inspector.sync.RecoveryCopyEntry
import dev.sebastiano.ciacola.inspector.sync.RecoverySource
import dev.sebastiano.ciacola.studio.ActiveDeckSession
import dev.sebastiano.ciacola.studio.RefusedNotesGuard
import dev.sebastiano.ciacola.studio.StudioDeckSessionHolder
import dev.sebastiano.ciacola.studio.StudioDeckSwitch
import dev.sebastiano.ciacola.studio.StudioNotice
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.preOpenDeckSession
import dev.sebastiano.ciacola.studio.rememberDocumentSyncController
import dev.sebastiano.ciacola.studio.rememberStudioDeckSwitch
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whatever way the user opens or leaves a deck, the last choice wins. The commands, the switch, the deck files
 * and their locks are the real ones. Only the disks are slow.
 */
@OptIn(ExperimentalPathApi::class, ExperimentalTestApi::class)
class LastDeckChoiceTest {
    private val root: Path = Files.createTempDirectory("ciacola-last-choice-").toRealPath()

    /** The disk that says which deck a file holds. */
    private val disk = StalledDispatcher()

    /** The disk of the open deck, which saves it. */
    private val saveDisk = StalledDispatcher().apply { answers = true }

    /** Runs in every load of a deck, after its file is open. */
    private var whileLoading: suspend () -> Unit = {}

    private val requests = OpenFileRequests()
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val lints = mutableListOf<DocumentDeckLintController>()
    private val slow = writeDeck("slow")
    private val talk = writeDeck("talk")
    private val open = writeDeck("open")
    private val sessions = StudioDeckSessionHolder(openFirstDeck())
    private val host = StudioAppHost(
        initialLaunch = null,
        recentDecks = RecentDecks(RecentDecksStore(root.resolve("config").resolve(RecentDecksStore.FILE_NAME)), hostScope),
        scope = hostScope,
        io = disk,
        openRequests = requests,
        openLaunch = { entry ->
            val session = openSession(entry, loadToken = 0)
            StudioLaunch(root, root.resolve(".storyboard"), root.resolve("recovery"), session, mutableListOf())
        },
    )
    private val workspace = sessions.active.store.let { store ->
        StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store),
            elementController = DocumentElementInspectorController(store),
            themeController = DocumentThemeInspectorController(store),
            lintController = newLint(store),
        )
    }
    private val guard = RefusedNotesGuard(workspace) { null }
    private lateinit var deckSwitch: StudioDeckSwitch
    private lateinit var commands: DeckFileCommands
    private lateinit var uiScope: CoroutineScope
    private var closed by mutableIntStateOf(0)

    @AfterTest
    fun cleanUp() {
        lints.forEach { it.close() }
        host.close()
        sessions.close()
        // The recent decks can still be written, and that uses the folder.
        disk.answers = true
        disk.runAll()
        runBlocking { withTimeoutOrNull(10_000) { hostScope.coroutineContext.job.join() } }
        root.deleteRecursively()
    }

    private fun newLint(store: DeckDocumentStore) = DocumentDeckLintController(store).also { lints += it }

    private fun text(id: String, title: String = id) =
        CanonicalJson.print(DeckDocument(id = id, title = title, slides = listOf(SlideSpec(id = "s1"))))

    private fun writeDeck(id: String): Path = Files.writeString(root.resolve("$id.deck.json"), text(id))

    private fun openFirstDeck(): ActiveDeckSession {
        val store = DeckDocumentStore()
        val sync = DeckFileSync(open, root.resolve("recovery"), store, ioDispatcher = saveDisk)
        assertEquals(DeckLoadState.Loaded, runBlocking { sync.open() })
        return ActiveDeckSession(deckEntryToOpen(open), DeckSource.File(open, assetsDir = null), store, sync, loadToken = 0)
    }

    private suspend fun openSession(entry: DeckEntry, loadToken: Int): ActiveDeckSession {
        val session = preOpenDeckSession(entry, root.resolve("recovery"), loadToken, decksDirProperty = null, dataDir = root.resolve("data"))
        try {
            whileLoading()
        } catch (t: Throwable) {
            // As preOpenDeckSession does when it is cancelled or fails.
            session.closeFiles()
            throw t
        }
        return session
    }

    /** The parts of the Studio root that open and leave decks. */
    @Composable
    private fun Studio() {
        val session = sessions.active
        val store = session.store
        val sync = rememberDocumentSyncController(store, session.fileSync, session.entry, session.documentCopy)
        val lint = remember(store) { newLint(store) }
        val timeline = remember(store) { DocumentTimelineController(store) }
        val element = remember(store) { DocumentElementInspectorController(store) }
        val theme = remember(store) { DocumentThemeInspectorController(store) }
        workspace.swapControllers(store, timeline, element, theme, lint, sync, null)
        uiScope = rememberCoroutineScope()
        deckSwitch = rememberStudioDeckSwitch(sessions, workspace, guard, uiScope, host.deckLoads, openSession = ::openSession, openWithoutStudio = host::openDeck) {}
        commands = studioDeckFileCommands(
            host, workspace, uiScope, deckSwitch.choices, openFile = { open },
            openDeck = { deckSwitch.openDeck(it, fromFilePicker = true) },
            closeDeck = { deckSwitch.chooseToLeave { closed++ } },
        )
    }

    private fun ComposeUiTest.await(condition: () -> Boolean) = waitUntil(timeoutMillis = 30_000) {
        Snapshot.sendApplyNotifications()
        condition()
    }

    /** Gives a deck that should not open the time to open. */
    private fun ComposeUiTest.staysOn(id: String) {
        repeat(40) {
            Snapshot.sendApplyNotifications()
            waitForIdle()
            assertEquals(id, sessions.active.entry.id)
            Thread.sleep(25)
        }
    }

    private fun recent(file: Path) = RecentDeckItem(RecentDeck(file.toString(), title = file.fileName.toString()))

    /** Starts to open the slow deck with [choose], and returns while its file is still read. */
    private fun ComposeUiTest.chooseSlowDeck(choose: () -> Unit) {
        setContent { Studio() }
        runOnIdle(choose)
        await { disk.isWaiting }
        disk.answers = true
    }

    /** The disk of the slow deck answers after all. */
    private fun ComposeUiTest.slowDeckArrivesAndStaysAway(shown: String) {
        disk.runAll()
        staysOn(shown)
        assertNull(workspace.notice, "nothing is said about the deck that the user left behind")
    }

    @Test
    fun aRecentDeckDoesNotReplaceTheOneChosenLaterInTheDeckList() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        await { sessions.active.entry.id == "talk" }
        slowDeckArrivesAndStaysAway("talk")
    }

    @Test
    fun aRecentDeckDoesNotReplaceTheFileChosenLaterWithOpen() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        runOnIdle { commands.onOpenFile(talk) }
        await { sessions.active.entry.id == "talk" }
        slowDeckArrivesAndStaysAway("talk")
    }

    @Test
    fun aFileFromOpenDoesNotReplaceTheDeckChosenLater() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenFile(slow) }
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(talk)) }
        await { sessions.active.entry.id == "talk" }
        slowDeckArrivesAndStaysAway("talk")
    }

    @Test
    fun aFileFromTheSystemDoesNotReplaceTheRecentDeckChosenLater() = runComposeUiTest {
        chooseSlowDeck { requests.submit(listOf(slow)) }
        runOnIdle { commands.onOpenRecent(recent(talk)) }
        await { sessions.active.entry.id == "talk" }
        slowDeckArrivesAndStaysAway("talk")
        assertNull(requests.pending, "the request is not kept for later")

        // The next request opens as before.
        requests.submit(listOf(open))
        await { sessions.active.entry.id == "open" }
    }

    @Test
    fun aDeckShortcutDoesNotReplaceTheDeckChosenLater() = runComposeUiTest {
        val catalog = DeckCatalogRefreshCoordinator(discover = { withContext(disk) { listOf(deckEntryToOpen(slow)) } })
        chooseSlowDeck {
            deckSwitch.chooseDeckAt(0, shown = { emptyList() }) { onResult ->
                catalog.launchActionRefresh(uiScope, forceRefresh = true, onPublish = {}, onResult = onResult)
            }
        }
        runOnIdle { commands.onOpenRecent(recent(talk)) }
        await { sessions.active.entry.id == "talk" }
        slowDeckArrivesAndStaysAway("talk")
    }

    @Test
    fun choosingTheOpenDeckAgainStopsTheOneThatIsRead() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        runOnIdle { deckSwitch.chooseDeck(sessions.active.entry) }
        slowDeckArrivesAndStaysAway("open")
    }

    @Test
    fun closeDeckStopsTheDeckThatIsRead() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        runOnIdle { commands.onCloseDeck() }
        await { closed == 1 }
        slowDeckArrivesAndStaysAway("open")
    }

    @Test
    fun aRecoveryCopyStopsTheDeckThatIsRead() = runComposeUiTest {
        val copy = Files.writeString(root.resolve("copy.json"), text("open", title = "Copy"))
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        val entry = RecoveryCopyEntry(copy.toString(), "copy", copy, RecoverySource.AppDataRecovery, modifiedMillis = 0L)
        runOnIdle { assertNotNull(workspace.syncController).openRecoveryEntry(entry) }
        slowDeckArrivesAndStaysAway("open")
        assertEquals("Copy", sessions.active.store.document.title)
    }

    @Test
    fun whenTheLastChoiceFailsTheUserStaysAndSeesOnlyItsError() = runComposeUiTest {
        chooseSlowDeck { commands.onOpenRecent(recent(slow)) }
        runOnIdle { commands.onOpenFile(root.resolve("gone.deck.json")) }
        await { workspace.notice != null }
        disk.runAll()
        staysOn("open")
        assertEquals("Could not open “gone.deck.json”: the file is not there any more.", workspace.notice?.message)
        assertEquals(StudioNotice.Kind.Error, workspace.notice?.kind)
    }

    @Test
    fun aDeckThatWaitsForTheSaveOfTheOpenOneCanStillBeStopped() = runComposeUiTest {
        disk.answers = true
        setContent { Studio() }
        waitForIdle()
        sessions.active.store.edit { it.copy(title = "Edited") }
        saveDisk.answers = false
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(slow)) }
        await { saveDisk.isWaiting }
        runOnIdle { deckSwitch.chooseDeck(sessions.active.entry) }

        saveDisk.answers = true
        saveDisk.runAll()
        staysOn("open")
        assertTrue("Edited" in Files.readString(open), "the save itself is not interrupted")
        assertFalse(deckSwitch.isLeavingDeck(), "the text fields take text again")
    }

    @Test
    fun theQuestionAboutAStoppedChoiceGoesAway() = runComposeUiTest {
        disk.answers = true
        setContent { Studio() }
        waitForIdle()
        sessions.active.store.edit { it.copy(title = "Mine") }
        Files.writeString(open, text("open", title = "Theirs"))
        val sync = assertNotNull(workspace.syncController)
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(slow)) }
        await { sync.closeGuard is CloseGuardState.Confirming }

        runOnIdle { deckSwitch.chooseDeck(sessions.active.entry) }
        assertIs<CloseGuardState.Idle>(sync.closeGuard)
        // Its recovery copy can be ready only now.
        runOnIdle { deckSwitch.finishHeldLeave() }
        staysOn("open")
        assertEquals("Mine", sessions.active.store.document.title)
    }

    @Test
    fun aStoppedDeckThatFailsLaterShowsNoError() = runComposeUiTest {
        disk.answers = true
        val answer = CountDownLatch(1)
        val asked = CountDownLatch(1)
        setContent { Studio() }
        whileLoading = {
            withContext(Dispatchers.IO) {
                asked.countDown()
                answer.await(30, TimeUnit.SECONDS)
                throw IOException("The disk is gone")
            }
        }
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(slow)) }
        await { asked.count == 0L }
        runOnIdle { deckSwitch.chooseDeck(sessions.active.entry) }
        answer.countDown()
        staysOn("open")
        assertNull(workspace.notice)
    }

    @Test
    fun aDeckChosenTwiceOnASlowDiskDoesNotOpenReadOnly() = runComposeUiTest {
        disk.answers = true
        val loadDisk = StalledDispatcher()
        setContent { Studio() }
        whileLoading = { withContext(loadDisk) {} }
        runOnIdle { commands.onOpenRecent(recent(slow)) }
        await { loadDisk.isWaiting }

        // The first load holds the lock of the file until the disk answers.
        runOnIdle { commands.onOpenRecent(recent(slow)) }
        staysOn("open")
        loadDisk.answers = true
        loadDisk.runAll()
        await { sessions.active.entry.id == "slow" }
        assertFalse(sessions.active.store.isReadOnly, "Studio did not lock itself out")
        assertNull(workspace.notice)
    }

    @Test
    fun aDeckThatWasLoadingAtCloseDeckDoesNotOpenReadOnlyFromTheWelcomeWindow() = runComposeUiTest {
        disk.answers = true
        val loadDisk = StalledDispatcher()
        // Close Deck removes Studio, and that cancels its scope.
        setContent { if (closed == 0) Studio() }
        whileLoading = { withContext(loadDisk) {} }
        runOnIdle { deckSwitch.chooseDeck(deckEntryToOpen(slow)) }
        await { loadDisk.isWaiting }
        runOnIdle { commands.onCloseDeck() }
        await { closed == 1 }
        waitForIdle()

        runOnIdle { host.openFile(slow) }
        staysOn("open")
        assertNull(host.launch, "the disk did not answer yet")
        loadDisk.answers = true
        loadDisk.runAll()
        await { host.launch != null }
        val opened = assertNotNull(host.launch).sessions.active
        assertEquals("slow", opened.entry.id)
        assertFalse(opened.store.isReadOnly, "the load that Close Deck stopped gave its lock back first")
        assertNull(host.problem)
    }

    @Test
    fun typedTextIsSavedBeforeTheSwitch() = runComposeUiTest {
        disk.answers = true
        setContent { Studio() }
        val store = sessions.active.store
        val unregister = workspace.pendingTextEdits.register(flush = { store.edit { it.copy(title = "Typed") } })
        runOnIdle { commands.onOpenRecent(recent(talk)) }
        await { sessions.active.entry.id == "talk" }
        unregister()
        assertTrue("Typed" in Files.readString(open))
    }
}
